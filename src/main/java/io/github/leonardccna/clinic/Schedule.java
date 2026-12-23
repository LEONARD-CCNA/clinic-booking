package io.github.leonardccna.clinic;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Doctors, their working hours, and the times that are still open. */
@Service
public class Schedule {
    public record Doctor(long id, String name, String speciality) {}

    public record Shift(DayOfWeek day, LocalTime from, LocalTime to, int slotMinutes) {}

    public record Slot(OffsetDateTime startsAt, OffsetDateTime endsAt) {}

    record Period(Instant from, Instant to) {
        boolean overlaps(Period other) {
            return from.isBefore(other.to) && other.from.isBefore(to);
        }
    }

    private final JdbcClient db;
    private final Clock clock;
    private final ClinicSettings settings;

    Schedule(JdbcClient db, Clock clock, ClinicSettings settings) {
        this.db = db;
        this.clock = clock;
        this.settings = settings;
    }

    static Timestamp sql(Instant t) {
        return Timestamp.from(t);
    }

    OffsetDateTime local(Instant t) {
        return t.atZone(settings.zone()).toOffsetDateTime();
    }

    public List<Doctor> doctors() {
        return db.sql("SELECT id, name, speciality FROM doctors ORDER BY name").query(Doctor.class).list();
    }

    public Doctor doctor(long id) {
        return db.sql("SELECT id, name, speciality FROM doctors WHERE id = ?").param(id).query(Doctor.class).optional()
                .orElseThrow(() -> Problem.notFound("There's no doctor " + id + "."));
    }

    @Transactional
    public Doctor addDoctor(String name, String speciality) {
        var key = new org.springframework.jdbc.support.GeneratedKeyHolder();
        db.sql("INSERT INTO doctors (name, speciality) VALUES (?, ?)").param(name.strip()).param(speciality.strip()).update(key, "id");
        return doctor(key.getKeyAs(Long.class));
    }

    public List<Shift> shifts(long doctor) {
        return db.sql("SELECT weekday, starts, ends, slot_minutes FROM shifts WHERE doctor_id = ? ORDER BY weekday, starts").param(doctor)
                .query((r, n) -> new Shift(DayOfWeek.of(r.getInt(1)), r.getObject(2, LocalTime.class), r.getObject(3, LocalTime.class), r.getInt(4)))
                .list();
    }

    /** Replaces a doctor's weekly hours. Appointments already made are kept. */
    @Transactional
    public List<Shift> setShifts(long doctor, List<Shift> shifts) {
        lock(doctor);
        List<Shift> sorted = shifts.stream().sorted(Comparator.comparing(Shift::day).thenComparing(Shift::from)).toList();
        for (int i = 0; i < sorted.size(); i++) {
            Shift s = sorted.get(i);
            if (!s.from().plusMinutes(s.slotMinutes()).isAfter(s.from()) || s.from().plusMinutes(s.slotMinutes()).isAfter(s.to())) {
                throw Problem.invalid(s.day() + " " + s.from() + " to " + s.to() + " has no room for a " + s.slotMinutes() + " minute appointment.");
            }
            if (i > 0 && sorted.get(i - 1).day() == s.day() && s.from().isBefore(sorted.get(i - 1).to())) {
                throw Problem.invalid("Two shifts on " + s.day() + " overlap.");
            }
        }
        db.sql("DELETE FROM shifts WHERE doctor_id = ?").param(doctor).update();
        for (Shift s : sorted) {
            db.sql("INSERT INTO shifts (doctor_id, weekday, starts, ends, slot_minutes) VALUES (?, ?, ?, ?, ?)")
                    .params(doctor, s.day().getValue(), s.from(), s.to(), s.slotMinutes()).update();
        }
        return shifts(doctor);
    }

    /** Marks a doctor as away. Refused while patients are booked then, so that nobody turns up to an empty room. */
    @Transactional
    public void addTimeOff(long doctor, Instant from, Instant to, String reason) {
        lock(doctor);
        if (!from.isBefore(to)) {
            throw Problem.invalid("Time off has to end after it starts.");
        }
        int booked = db.sql("SELECT count(*) FROM appointments WHERE doctor_id = ? AND held_from IS NOT NULL AND starts_at < ? AND ends_at > ?")
                .params(doctor, sql(to), sql(from)).query(Integer.class).single();
        if (booked > 0) {
            throw Problem.conflict(booked + (booked == 1 ? " appointment is" : " appointments are") + " booked in that time. Move or cancel first.");
        }
        db.sql("INSERT INTO time_off (doctor_id, starts_at, ends_at, reason) VALUES (?, ?, ?, ?)").params(doctor, sql(from), sql(to), reason).update();
    }

    /**
     * Holds the doctor's row until the transaction ends, so that changes to one doctor's day happen one at a time.
     * Bookings with other doctors carry on.
     */
    void lock(long doctor) {
        db.sql("SELECT id FROM doctors WHERE id = ? FOR UPDATE").param(doctor).query(Long.class).optional()
                .orElseThrow(() -> Problem.notFound("There's no doctor " + doctor + "."));
    }

    /** The open times on some days, for patients to choose from. */
    public List<Slot> open(long doctor, LocalDate from, int days) {
        doctor(doctor);
        LocalDate today = LocalDate.now(clock);
        LocalDate first = from.isBefore(today) ? today : from;
        LocalDate end = from.plusDays(days);
        LocalDate last = today.plusDays(settings.daysAhead() + 1L);
        return between(doctor, first, end.isBefore(last) ? end : last, clock.instant().plus(settings.notice())).stream()
                .map(p -> new Slot(local(p.from()), local(p.to()))).toList();
    }

    /** The open slot that starts exactly then, if there is one. */
    Optional<Period> openAt(long doctor, Instant start, Instant earliest) {
        LocalDate day = start.atZone(settings.zone()).toLocalDate();
        return between(doctor, day, day.plusDays(1), earliest).stream().filter(p -> p.from().equals(start)).findFirst();
    }

    private List<Period> between(long doctor, LocalDate from, LocalDate end, Instant earliest) {
        if (!from.isBefore(end)) {
            return List.of();
        }
        ZoneId zone = settings.zone();
        Instant start = from.atStartOfDay(zone).toInstant();
        Instant stop = end.atStartOfDay(zone).toInstant();
        List<Period> taken = db.sql("""
                SELECT starts_at, ends_at FROM appointments WHERE doctor_id = :d AND held_from IS NOT NULL AND starts_at < :to AND ends_at > :from
                UNION ALL
                SELECT starts_at, ends_at FROM time_off WHERE doctor_id = :d AND starts_at < :to AND ends_at > :from""")
                .param("d", doctor).param("from", sql(start)).param("to", sql(stop))
                .query((r, n) -> new Period(r.getTimestamp(1).toInstant(), r.getTimestamp(2).toInstant())).list();
        List<Shift> shifts = shifts(doctor);
        List<Period> out = new ArrayList<>();
        for (LocalDate day = from; day.isBefore(end); day = day.plusDays(1)) {
            Set<Instant> seen = new HashSet<>();
            for (Shift s : shifts) {
                if (s.day() != day.getDayOfWeek()) {
                    continue;
                }
                int minutes = (int) java.time.Duration.between(s.from(), s.to()).toMinutes();
                for (int at = 0; at + s.slotMinutes() <= minutes; at += s.slotMinutes()) {
                    Instant t = day.atTime(s.from()).plusMinutes(at).atZone(zone).toInstant();
                    Period p = new Period(t, t.plusSeconds(s.slotMinutes() * 60L));
                    if (!t.isBefore(earliest) && taken.stream().noneMatch(p::overlaps) && seen.add(t)) {
                        out.add(p);
                    }
                }
            }
        }
        return out;
    }
}
