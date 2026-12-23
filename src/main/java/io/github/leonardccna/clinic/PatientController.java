package io.github.leonardccna.clinic;

import java.net.URI;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.github.leonardccna.clinic.Appointments.Appointment;

/** What anyone can do. An appointment's reference is what proves it's theirs. */
@RestController
@RequestMapping("/api")
class PatientController {
    record Booking(@NotNull Long doctorId, @NotNull OffsetDateTime startsAt, @NotBlank @Size(max = 100) String patientName,
                   @NotBlank @Size(max = 30) String phone, @Size(max = 500) String reason) {}

    record Move(@NotNull OffsetDateTime startsAt) {}

    private final Schedule schedule;
    private final Appointments appointments;
    private final ClinicSettings settings;
    private final Clock clock;

    PatientController(Schedule schedule, Appointments appointments, ClinicSettings settings, Clock clock) {
        this.schedule = schedule;
        this.appointments = appointments;
        this.settings = settings;
        this.clock = clock;
    }

    @GetMapping("/clinic")
    Map<String, Object> clinic() {
        return Map.of("name", settings.name(), "today", LocalDate.now(clock), "daysAhead", settings.daysAhead());
    }

    @GetMapping("/doctors")
    List<Schedule.Doctor> doctors() {
        return schedule.doctors();
    }

    @GetMapping("/doctors/{id}/slots")
    List<Schedule.Slot> slots(@PathVariable long id, @RequestParam(required = false) LocalDate from, @RequestParam(defaultValue = "7") int days) {
        if (days < 1 || days > 31) {
            throw Problem.invalid("Ask for 1 to 31 days at a time.");
        }
        return schedule.open(id, from == null ? LocalDate.now(clock) : from, days);
    }

    @PostMapping("/appointments")
    ResponseEntity<Appointment> book(@Valid @RequestBody Booking b) {
        Appointment a = appointments.book(b.doctorId(), b.startsAt().toInstant(), b.patientName(), b.phone(), b.reason(), false);
        return ResponseEntity.created(URI.create("/api/appointments/" + a.reference())).body(a);
    }

    @GetMapping("/appointments/{reference}")
    Appointment find(@PathVariable String reference) {
        return appointments.find(reference);
    }

    @PostMapping("/appointments/{reference}/cancel")
    Appointment cancel(@PathVariable String reference) {
        return appointments.cancel(reference, false);
    }

    @PostMapping("/appointments/{reference}/move")
    Appointment move(@PathVariable String reference, @Valid @RequestBody Move m) {
        return appointments.move(reference, m.startsAt().toInstant(), false);
    }
}
