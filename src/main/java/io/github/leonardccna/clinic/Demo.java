package io.github.leonardccna.clinic;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.util.List;
import java.util.stream.Stream;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Adds three doctors to an empty clinic, for trying it out: run with --clinic.demo=true. */
@Component
@ConditionalOnProperty(name = "clinic.demo", havingValue = "true")
class Demo implements ApplicationRunner {
    private final Schedule schedule;

    Demo(Schedule schedule) {
        this.schedule = schedule;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!schedule.doctors().isEmpty()) {
            return;
        }
        List<DayOfWeek> weekdays = List.of(DayOfWeek.values()).subList(0, 5);
        long a = schedule.addDoctor("Dr Wanjiru Kamau", "General practice").id();
        schedule.setShifts(a, weekdays.stream().flatMap(d -> Stream.of(shift(d, "08:00", "12:00", 20), shift(d, "14:00", "17:00", 20))).toList());
        long b = schedule.addDoctor("Dr Otieno Ouma", "Dentist").id();
        schedule.setShifts(b, List.of(shift(DayOfWeek.TUESDAY, "09:00", "13:00", 40), shift(DayOfWeek.THURSDAY, "09:00", "13:00", 40), shift(DayOfWeek.SATURDAY, "09:00", "12:00", 40)));
        long c = schedule.addDoctor("Dr Halima Noor", "Children's doctor").id();
        schedule.setShifts(c, weekdays.stream().map(d -> shift(d, "10:00", "15:00", 30)).toList());
    }

    private static Schedule.Shift shift(DayOfWeek day, String from, String to, int minutes) {
        return new Schedule.Shift(day, LocalTime.parse(from), LocalTime.parse(to), minutes);
    }
}
