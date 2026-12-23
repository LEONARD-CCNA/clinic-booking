package io.github.leonardccna.clinic;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import io.github.leonardccna.clinic.Appointments.Appointment;

/** What only the clinic's staff can do. {@link Security} asks for a sign-in on every path here. */
@RestController
@RequestMapping("/api/staff")
class StaffController {
    record NewDoctor(@NotBlank @Size(max = 100) String name, @NotBlank @Size(max = 100) String speciality) {}

    record Hours(@NotNull DayOfWeek day, @NotNull LocalTime from, @NotNull LocalTime to, @Min(5) @Max(240) int slotMinutes) {}

    record Week(@NotNull List<@Valid Hours> shifts) {}

    record Away(@NotNull OffsetDateTime from, @NotNull OffsetDateTime to, @NotBlank @Size(max = 200) String reason) {}

    record Move(@NotNull OffsetDateTime startsAt) {}

    record Attendance(@NotNull Boolean attended) {}

    private final Schedule schedule;
    private final Appointments appointments;
    private final Clock clock;

    StaffController(Schedule schedule, Appointments appointments, Clock clock) {
        this.schedule = schedule;
        this.appointments = appointments;
        this.clock = clock;
    }

    @PostMapping("/doctors")
    @ResponseStatus(HttpStatus.CREATED)
    Schedule.Doctor addDoctor(@Valid @RequestBody NewDoctor d) {
        return schedule.addDoctor(d.name(), d.speciality());
    }

    @GetMapping("/doctors/{id}/hours")
    List<Schedule.Shift> hours(@PathVariable long id) {
        schedule.doctor(id);
        return schedule.shifts(id);
    }

    @PutMapping("/doctors/{id}/hours")
    List<Schedule.Shift> setHours(@PathVariable long id, @Valid @RequestBody Week week) {
        return schedule.setShifts(id, week.shifts().stream().map(h -> new Schedule.Shift(h.day(), h.from(), h.to(), h.slotMinutes())).toList());
    }

    @PostMapping("/doctors/{id}/time-off")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void timeOff(@PathVariable long id, @Valid @RequestBody Away a) {
        schedule.addTimeOff(id, a.from().toInstant(), a.to().toInstant(), a.reason());
    }

    @GetMapping("/day")
    List<Appointment> day(@RequestParam(required = false) LocalDate date) {
        return appointments.day(date == null ? LocalDate.now(clock) : date);
    }

    /** For patients who phone or walk in. */
    @PostMapping("/appointments")
    @ResponseStatus(HttpStatus.CREATED)
    Appointment book(@Valid @RequestBody PatientController.Booking b) {
        return appointments.book(b.doctorId(), b.startsAt().toInstant(), b.patientName(), b.phone(), b.reason(), true);
    }

    @PostMapping("/appointments/{reference}/cancel")
    Appointment cancel(@PathVariable String reference) {
        return appointments.cancel(reference, true);
    }

    @PostMapping("/appointments/{reference}/move")
    Appointment move(@PathVariable String reference, @Valid @RequestBody Move m) {
        return appointments.move(reference, m.startsAt().toInstant(), true);
    }

    @PostMapping("/appointments/{reference}/attendance")
    Appointment attendance(@PathVariable String reference, @Valid @RequestBody Attendance a) {
        return appointments.mark(reference, a.attended());
    }
}
