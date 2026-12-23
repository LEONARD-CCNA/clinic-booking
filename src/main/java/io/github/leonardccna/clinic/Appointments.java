package io.github.leonardccna.clinic;

import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.leonardccna.clinic.Schedule.Period;

/** Booking, moving and cancelling. */
@Service
public class Appointments {
    public enum Status { BOOKED, CANCELLED, ATTENDED, NO_SHOW }

    public record Appointment(String reference, long doctorId, String doctor, OffsetDateTime startsAt, OffsetDateTime endsAt,
                              String patientName, String phone, String reason, Status status) {}

    /** Letters and digits that can't be mistaken for each other when read out over the phone. */
    private static final String ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";
    private static final DateTimeFormatter SAY = DateTimeFormatter.ofPattern("EEEE d MMMM 'at' HH:mm", Locale.ENGLISH);
    private static final String SELECT = """
            SELECT a.reference, a.doctor_id, d.name, a.starts_at, a.ends_at, a.patient_name, a.phone, a.reason, a.status
            FROM appointments a JOIN doctors d ON d.id = a.doctor_id\s""";

    private final JdbcClient db;
    private final Schedule schedule;
    private final Clock clock;
    private final ClinicSettings settings;
    private final SecureRandom random = new SecureRandom();

    Appointments(JdbcClient db, Schedule schedule, Clock clock, ClinicSettings settings) {
        this.db = db;
        this.schedule = schedule;
        this.clock = clock;
        this.settings = settings;
    }

    private Appointment read(ResultSet r, int row) throws SQLException {
        return new Appointment(r.getString(1), r.getLong(2), r.getString(3), schedule.local(r.getTimestamp(4).toInstant()),
                schedule.local(r.getTimestamp(5).toInstant()), r.getString(6), r.getString(7), r.getString(8), Status.valueOf(r.getString(9)));
    }

    private String newReference() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 10; i++) {
            b.append(i == 5 ? "-" : "").append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return b.toString();
    }

    String say(Instant t) {
        return SAY.format(t.atZone(settings.zone()));
    }

    @Transactional
    public Appointment book(long doctor, Instant start, String patient, String phone, String reason, boolean staff) {
        String number = Phones.normal(phone);
        schedule.lock(doctor);
        Instant now = clock.instant();
        Period slot = slot(doctor, start, now, staff);
        // One phone may book for a whole family, but not fill up the clinic's day.
        int upcoming = db.sql("SELECT count(*) FROM appointments WHERE phone = ? AND status = 'BOOKED' AND starts_at > ?")
                .params(number, Schedule.sql(now)).query(Integer.class).single();
        if (!staff && upcoming >= settings.mostUpcomingPerPhone()) {
            throw Problem.conflict("This number already has " + upcoming + " appointments coming up. Call the clinic to book more.");
        }
        String reference = newReference();
        try {
            db.sql("""
                    INSERT INTO appointments (reference, doctor_id, starts_at, ends_at, held_from, patient_name, phone, reason, status, created_at, reminded_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'BOOKED', ?, ?)""")
                    .params(reference, doctor, Schedule.sql(slot.from()), Schedule.sql(slot.to()), Schedule.sql(slot.from()), patient.strip(), number,
                            reason == null || reason.isBlank() ? null : reason.strip(), Schedule.sql(now), reminded(slot, now))
                    .update();
        } catch (DuplicateKeyException e) {
            // The lock above should make this impossible. The database has the last word all the same.
            throw taken(start);
        }
        return find(reference);
    }

    /**
     * Someone who books for today or tomorrow doesn't need a message about it minutes later, so those count as reminded
     * already.
     */
    private java.sql.Timestamp reminded(Period slot, Instant now) {
        return slot.from().isAfter(now.plus(settings.remindBefore())) ? null : Schedule.sql(now);
    }

    /** Finds the open slot that starts then, or says why there isn't one. Staff can fit someone in at the last minute. */
    private Period slot(long doctor, Instant start, Instant now, boolean staff) {
        if (start.isBefore(now)) {
            throw Problem.conflict(say(start) + " has passed.");
        }
        if (!staff && start.isBefore(now.plus(settings.notice()))) {
            throw Problem.conflict("Appointments have to be booked at least " + say(settings.notice()) + " ahead.");
        }
        if (start.isAfter(now.plus(Duration.ofDays(settings.daysAhead() + 1L)))) {
            throw Problem.conflict("Appointments can be booked up to " + settings.daysAhead() + " days ahead.");
        }
        return schedule.openAt(doctor, start, now).orElseThrow(() -> taken(start));
    }

    private Problem taken(Instant start) {
        return Problem.conflict(say(start) + " isn't open. Someone may have just taken it; choose another time.");
    }

    private static String say(Duration d) {
        long hours = d.toHours();
        return hours == 1 ? "an hour" : hours > 1 ? hours + " hours" : d.toMinutes() + " minutes";
    }

    public Appointment find(String reference) {
        return db.sql(SELECT + "WHERE a.reference = ?").param(reference.strip().toUpperCase(Locale.ROOT)).query(this::read).optional()
                .orElseThrow(() -> Problem.notFound("There's no appointment with that reference."));
    }

    /** Finds an appointment and holds its doctor's day still, so its state can't change underneath us. */
    private Appointment hold(String reference) {
        schedule.lock(find(reference).doctorId());
        return find(reference);
    }

    private void mayChange(Appointment a, boolean staff, String verb) {
        if (a.status() != Status.BOOKED) {
            throw Problem.conflict("This appointment is " + a.status().name().toLowerCase(Locale.ROOT).replace('_', ' ') + ", so it can't be " + verb + ".");
        }
        if (!staff && clock.instant().isAfter(a.startsAt().toInstant().minus(settings.changeUntil()))) {
            throw Problem.conflict("It's less than " + say(settings.changeUntil()) + " to go, so please call the clinic.");
        }
    }

    @Transactional
    public Appointment cancel(String reference, boolean staff) {
        Appointment a = hold(reference);
        if (a.status() == Status.CANCELLED) {
            return a; // asking twice is fine
        }
        mayChange(a, staff, "cancelled");
        db.sql("UPDATE appointments SET status = 'CANCELLED', held_from = NULL WHERE reference = ?").param(a.reference()).update();
        return find(a.reference());
    }

    /** Moves an appointment to another open time with the same doctor. If that time is gone, the old one is kept. */
    @Transactional
    public Appointment move(String reference, Instant start, boolean staff) {
        Appointment a = hold(reference);
        mayChange(a, staff, "moved");
        Instant now = clock.instant();
        // Let go of the old time first: the new one may touch it.
        db.sql("UPDATE appointments SET held_from = NULL WHERE reference = ?").param(a.reference()).update();
        Period slot = slot(a.doctorId(), start, now, staff);
        db.sql("UPDATE appointments SET starts_at = ?, ends_at = ?, held_from = ?, reminded_at = ? WHERE reference = ?")
                .params(Schedule.sql(slot.from()), Schedule.sql(slot.to()), Schedule.sql(slot.from()), reminded(slot, now), a.reference()).update();
        return find(a.reference());
    }

    /** Records whether the patient came. */
    @Transactional
    public Appointment mark(String reference, boolean attended) {
        Appointment a = hold(reference);
        if (a.status() == Status.CANCELLED) {
            throw Problem.conflict("This appointment was cancelled.");
        }
        if (clock.instant().isBefore(a.startsAt().toInstant().minus(Duration.ofHours(1)))) {
            throw Problem.conflict("This appointment is on " + say(a.startsAt().toInstant()) + ", which hasn't come yet.");
        }
        db.sql("UPDATE appointments SET status = ? WHERE reference = ?").params((attended ? Status.ATTENDED : Status.NO_SHOW).name(), a.reference()).update();
        return find(a.reference());
    }

    /** Everyone expected on a day, in order. */
    public List<Appointment> day(LocalDate date) {
        return db.sql(SELECT + "WHERE a.starts_at >= ? AND a.starts_at < ? AND a.status <> 'CANCELLED' ORDER BY a.starts_at, d.name")
                .params(Schedule.sql(date.atStartOfDay(settings.zone()).toInstant()), Schedule.sql(date.plusDays(1).atStartOfDay(settings.zone()).toInstant()))
                .query(this::read).list();
    }

    /** Appointments whose reminder is due, each handed out once even if two servers ask together. */
    @Transactional
    public List<Appointment> takeDueReminders() {
        Instant now = clock.instant();
        List<Appointment> due = db.sql(SELECT + """
                WHERE a.status = 'BOOKED' AND a.reminded_at IS NULL AND a.starts_at > :now AND a.starts_at <= :until ORDER BY a.starts_at""")
                .param("now", Schedule.sql(now)).param("until", Schedule.sql(now.plus(settings.remindBefore()))).query(this::read).list();
        return due.stream().filter(a ->
                db.sql("UPDATE appointments SET reminded_at = ? WHERE reference = ? AND reminded_at IS NULL")
                        .params(Schedule.sql(now), a.reference()).update() == 1).toList();
    }
}
