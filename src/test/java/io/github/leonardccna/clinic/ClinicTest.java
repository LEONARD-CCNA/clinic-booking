package io.github.leonardccna.clinic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;

import io.github.leonardccna.clinic.Appointments.Appointment;
import io.github.leonardccna.clinic.Appointments.Status;
import io.github.leonardccna.clinic.Schedule.Shift;
import io.github.leonardccna.clinic.Schedule.Slot;

/** The rules of the clinic, against a real database and a clock the tests can turn. */
@SpringBootTest(properties = {"clinic.staff.password=test", "clinic.reminder-check=1h", "spring.profiles.active=test"})
@Import(ClinicTest.Setup.class)
class ClinicTest {
    static final ZoneId NAIROBI = ZoneId.of("Africa/Nairobi");

    /** A clock that stays where it's put. */
    static final class TestClock extends Clock {
        volatile Instant now;

        void set(String local) {
            now = at(local);
        }

        @Override public ZoneId getZone() { return NAIROBI; }
        @Override public Clock withZone(ZoneId zone) { throw new UnsupportedOperationException(); }
        @Override public Instant instant() { return now; }
    }

    record Sent(String phone, String text) {}

    @TestConfiguration
    static class Setup {
        static final TestClock CLOCK = new TestClock();
        static final List<Sent> SENT = new ArrayList<>();

        static {
            CLOCK.set("2027-01-04T07:00"); // a Monday
        }

        @Bean @Primary Clock testClock() { return CLOCK; }

        @Bean Reminders.Sender sender() {
            return (phone, text) -> {
                if (phone.endsWith("13")) {
                    throw new IllegalStateException("the network is down");
                }
                SENT.add(new Sent(phone, text));
            };
        }
    }

    @Autowired Schedule schedule;
    @Autowired Appointments appointments;
    @Autowired Reminders reminders;
    @Autowired JdbcClient db;

    final TestClock clock = Setup.CLOCK;
    long doctor;

    static Instant at(String local) {
        return java.time.LocalDateTime.parse(local).atZone(NAIROBI).toInstant();
    }

    @BeforeEach
    void start() {
        for (String table : List.of("appointments", "time_off", "shifts", "doctors")) {
            db.sql("DELETE FROM " + table).update();
        }
        Setup.SENT.clear();
        clock.set("2027-01-04T07:00");
        doctor = schedule.addDoctor("Dr Wanjiru Kamau", "General practice").id();
        schedule.setShifts(doctor, List.of(shift(DayOfWeek.MONDAY, "08:00", "10:00", 30), shift(DayOfWeek.MONDAY, "14:00", "15:10", 30),
                shift(DayOfWeek.TUESDAY, "09:00", "10:00", 20)));
    }

    static Shift shift(DayOfWeek day, String from, String to, int minutes) {
        return new Shift(day, LocalTime.parse(from), LocalTime.parse(to), minutes);
    }

    List<String> open(String date) {
        return schedule.open(doctor, LocalDate.parse(date), 1).stream().map(Slot::startsAt).map(OffsetDateTime::toLocalTime).map(LocalTime::toString).toList();
    }

    Appointment book(String time, String phone) {
        return appointments.book(doctor, at(time), "Achieng Odhiambo", phone, "Checkup", false);
    }

    @Test
    void openTimesFollowTheDoctorsHours() {
        // 15:00 to 15:10 is too short for a visit, and it's 07:00, so 08:00 is just far enough ahead.
        assertThat(open("2027-01-04")).containsExactly("08:00", "08:30", "09:00", "09:30", "14:00", "14:30");
        assertThat(open("2027-01-05")).containsExactly("09:00", "09:20", "09:40");
        assertThat(open("2027-01-06")).isEmpty();
        clock.set("2027-01-04T08:01");
        assertThat(open("2027-01-04")).containsExactly("09:30", "14:00", "14:30");
        assertThat(open("2027-01-03")).as("yesterday").isEmpty();
        assertThat(schedule.open(doctor, LocalDate.parse("2027-01-04"), 7)).hasSize(6);
        assertThat(schedule.open(doctor, LocalDate.parse("2027-03-01"), 31)).as("beyond 60 days").allMatch(s -> s.startsAt().toLocalDate().isBefore(LocalDate.parse("2027-03-06")));
    }

    @Test
    void timesCarryTheClinicsOffset() {
        assertThat(schedule.open(doctor, LocalDate.parse("2027-01-04"), 1).getFirst().startsAt()).hasToString("2027-01-04T08:00+03:00");
    }

    @Test
    void aBookedTimeIsGoneUntilItsCancelled() {
        Appointment a = book("2027-01-04T14:00", "0712 345 678");
        assertThat(a.reference()).matches("[2-9A-Z]{5}-[2-9A-Z]{5}");
        assertThat(a.phone()).isEqualTo("+254712345678");
        assertThat(a.endsAt().toInstant()).isEqualTo(at("2027-01-04T14:30"));
        assertThat(open("2027-01-04")).doesNotContain("14:00");
        assertThatThrownBy(() -> book("2027-01-04T14:00", "0712345679")).isInstanceOf(Problem.class).hasMessageContaining("Monday 4 January at 14:00 isn't open");

        assertThat(appointments.cancel(a.reference().toLowerCase(), false).status()).isEqualTo(Status.CANCELLED);
        assertThat(appointments.cancel(a.reference(), false).status()).as("twice is fine").isEqualTo(Status.CANCELLED);
        Appointment b = book("2027-01-04T14:00", "0712345679");
        appointments.cancel(b.reference(), false);
        assertThat(open("2027-01-04")).as("a time can be cancelled more than once").contains("14:00");
    }

    @Test
    void onlyRealSlotsCanBeBooked() {
        for (String time : List.of("2027-01-04T14:10", "2027-01-04T12:00", "2027-01-06T09:00")) {
            assertThatThrownBy(() -> book(time, "0712345678")).as(time).hasMessageContaining("isn't open");
        }
        assertThatThrownBy(() -> book("2027-01-04T06:00", "0712345678")).hasMessageContaining("has passed");
        clock.set("2027-01-04T07:45");
        assertThatThrownBy(() -> book("2027-01-04T08:00", "0712345678")).hasMessageContaining("at least an hour ahead");
        assertThatThrownBy(() -> book("2027-04-05T08:00", "0712345678")).hasMessageContaining("up to 60 days");
        assertThatThrownBy(() -> appointments.book(999, at("2027-01-04T14:00"), "A", "0712345678", null, false)).hasMessageContaining("no doctor 999");
        assertThat(appointments.book(doctor, at("2027-01-04T08:00"), "A walk-in", "0712345678", " ", true).reason()).as("staff can fit someone in").isNull();
    }

    @Test
    void phoneNumbersComeInManyForms() {
        for (String ok : List.of("0712345678", "0712 345 678", "+254 712-345-678", "254712345678")) {
            assertThat(Phones.normal(ok)).isEqualTo("+254712345678");
        }
        assertThat(Phones.normal("0110 123 456")).isEqualTo("+254110123456");
        for (String bad : List.of("", "712345678", "071234567", "07123456789", "0812345678", "+255712345678", "07123x5678")) {
            assertThatThrownBy(() -> Phones.normal(bad)).as(bad).isInstanceOf(Problem.class);
        }
        assertThat(Reminders.hide("+254712345678")).isEqualTo("+2547*****678");
    }

    /** Fifty people press Book on the same time at once. */
    @Test
    void oneTimeGoesToOnePatient() throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Boolean>> all = new ArrayList<>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 50; i++) {
                String phone = "07123456%02d".formatted(i);
                all.add(pool.submit(() -> {
                    go.await();
                    try {
                        book("2027-01-04T14:00", phone);
                        return true;
                    } catch (Problem p) {
                        assertThat(p.status().value()).isEqualTo(409);
                        return false;
                    }
                }));
            }
            go.countDown();
        }
        int won = 0;
        for (Future<Boolean> f : all) {
            won += f.get() ? 1 : 0;
        }
        assertThat(won).isEqualTo(1);
        assertThat(appointments.day(LocalDate.parse("2027-01-04"))).hasSize(1);
    }

    /** The database refuses a double booking by itself, whatever the program does. */
    @Test
    void theDatabaseHasTheLastWord() {
        book("2027-01-04T14:00", "0712345678");
        assertThatThrownBy(() -> db.sql("""
                INSERT INTO appointments (reference, doctor_id, starts_at, ends_at, held_from, patient_name, phone, status, created_at)
                SELECT 'COPY', doctor_id, starts_at, ends_at, held_from, patient_name, phone, status, created_at FROM appointments""").update())
                .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
    }

    @Test
    void onePhoneCannotFillTheDay() {
        book("2027-01-04T08:30", "0712345678");
        book("2027-01-04T09:00", "+254712345678");
        Appointment third = book("2027-01-04T09:30", "254712345678");
        assertThatThrownBy(() -> book("2027-01-04T14:00", "0712345678")).hasMessageContaining("already has 3 appointments");
        appointments.cancel(third.reference(), false);
        book("2027-01-04T14:00", "0712345678");
    }

    @Test
    void movingKeepsTheOldTimeIfTheNewOneIsGone() {
        Appointment a = book("2027-01-04T14:00", "0712345678");
        book("2027-01-05T09:00", "0712345679");
        assertThatThrownBy(() -> appointments.move(a.reference(), at("2027-01-05T09:00"), false)).hasMessageContaining("isn't open");
        assertThat(open("2027-01-04")).as("still held").doesNotContain("14:00");

        Appointment moved = appointments.move(a.reference(), at("2027-01-05T09:20"), false);
        assertThat(moved.reference()).isEqualTo(a.reference());
        assertThat(moved.endsAt().toInstant()).as("Tuesday's visits are shorter").isEqualTo(at("2027-01-05T09:40"));
        assertThat(open("2027-01-04")).contains("14:00");
        appointments.cancel(a.reference(), false);
        assertThatThrownBy(() -> appointments.move(a.reference(), at("2027-01-05T09:40"), false)).hasMessageContaining("is cancelled");
    }

    @Test
    void lateChangesAreForStaff() {
        Appointment a = book("2027-01-04T14:00", "0712345678");
        clock.set("2027-01-04T12:01");
        assertThatThrownBy(() -> appointments.cancel(a.reference(), false)).hasMessageContaining("less than 2 hours to go");
        assertThatThrownBy(() -> appointments.move(a.reference(), at("2027-01-05T09:00"), false)).hasMessageContaining("call the clinic");
        assertThat(appointments.cancel(a.reference(), true).status()).isEqualTo(Status.CANCELLED);
    }

    @Test
    void timeOffClosesTheDayButNotOverPatients() {
        Appointment a = book("2027-01-04T14:00", "0712345678");
        assertThatThrownBy(() -> schedule.addTimeOff(doctor, at("2027-01-04T12:00"), at("2027-01-04T18:00"), "Training")).hasMessageContaining("1 appointment is booked");
        schedule.addTimeOff(doctor, at("2027-01-04T08:45"), at("2027-01-04T14:00"), "Training");
        assertThat(open("2027-01-04")).as("08:30 would run into it").containsExactly("08:00", "14:30");
        assertThatThrownBy(() -> book("2027-01-04T09:00", "0712345679")).hasMessageContaining("isn't open");
        assertThatThrownBy(() -> schedule.addTimeOff(doctor, at("2027-01-04T14:00"), at("2027-01-04T14:00"), "x")).hasMessageContaining("after it starts");
        appointments.cancel(a.reference(), false);
        schedule.addTimeOff(doctor, at("2027-01-04T12:00"), at("2027-01-04T18:00"), "Training");
    }

    @Test
    void hoursAreCheckedAndChangingThemKeepsBookings() {
        Appointment a = book("2027-01-04T14:00", "0712345678");
        assertThatThrownBy(() -> schedule.setShifts(doctor, List.of(shift(DayOfWeek.MONDAY, "08:00", "10:00", 30), shift(DayOfWeek.MONDAY, "09:59", "11:00", 30)))).hasMessageContaining("overlap");
        assertThatThrownBy(() -> schedule.setShifts(doctor, List.of(shift(DayOfWeek.MONDAY, "10:00", "08:00", 30)))).hasMessageContaining("no room");
        assertThatThrownBy(() -> schedule.setShifts(doctor, List.of(shift(DayOfWeek.MONDAY, "23:50", "23:59", 30)))).hasMessageContaining("no room");
        assertThat(schedule.shifts(doctor)).as("a refused change leaves the old hours").hasSize(3);
        // New hours with other slot lengths: anything that touches the booking stays closed.
        schedule.setShifts(doctor, List.of(shift(DayOfWeek.MONDAY, "13:00", "15:00", 45)));
        assertThat(open("2027-01-04")).containsExactly("13:00");
        assertThat(appointments.find(a.reference()).status()).isEqualTo(Status.BOOKED);
    }

    @Test
    void attendanceIsRecordedOnTheDay() {
        Appointment a = book("2027-01-04T14:00", "0712345678");
        assertThatThrownBy(() -> appointments.mark(a.reference(), true)).hasMessageContaining("hasn't come yet");
        clock.set("2027-01-04T14:05");
        assertThat(appointments.mark(a.reference(), false).status()).isEqualTo(Status.NO_SHOW);
        assertThat(appointments.mark(a.reference(), true).status()).as("they were only late").isEqualTo(Status.ATTENDED);
        assertThatThrownBy(() -> appointments.cancel(a.reference(), true)).hasMessageContaining("is attended");
    }

    @Test
    void everyoneGetsOneReminder() {
        book("2027-01-04T14:00", "0712345678"); // today: no reminder needed
        Appointment tomorrow = appointments.move(book("2027-01-11T14:00", "0712345679").reference(), at("2027-01-12T09:00"), false);
        book("2027-01-12T09:20", "0712345613"); // this one's message fails
        Appointment gone = book("2027-01-12T09:40", "0712345680");
        appointments.cancel(gone.reference(), false);
        reminders.sendDue();
        assertThat(Setup.SENT).as("too early").isEmpty();
        clock.set("2027-01-11T09:45");
        reminders.sendDue();
        reminders.sendDue();
        assertThat(Setup.SENT).containsExactly(new Sent("+254712345679", "Reminder from Roysambu Family Clinic: you have an appointment with Dr Wanjiru Kamau on "
                + "Tuesday 12 January at 09:00. To change it, use reference " + tomorrow.reference() + "."));
    }
}
