package io.github.leonardccna.clinic;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import io.github.leonardccna.clinic.Appointments.Appointment;

/** Sends each patient one reminder the day before. */
@Component
public class Reminders {
    /** How a message goes out. Add a bean of this type to send real ones through an SMS service. */
    public interface Sender {
        void send(String phone, String text);
    }

    private static final Logger LOG = LoggerFactory.getLogger(Reminders.class);

    private final Appointments appointments;
    private final ClinicSettings settings;
    private final Sender sender;

    Reminders(Appointments appointments, ClinicSettings settings, java.util.Optional<Sender> sender) {
        this.appointments = appointments;
        this.settings = settings;
        this.sender = sender.orElse((phone, text) -> LOG.info("reminder for {}: {}", hide(phone), text));
    }

    /** +254712345678 becomes +2547*****678, so that logs don't collect patients' numbers. */
    static String hide(String phone) {
        return phone.substring(0, 5) + "*****" + phone.substring(phone.length() - 3);
    }

    @Scheduled(fixedDelayString = "${clinic.reminder-check}", initialDelayString = "${clinic.reminder-check}")
    public void sendDue() {
        for (Appointment a : appointments.takeDueReminders()) {
            String text = "Reminder from " + settings.name() + ": you have an appointment with " + a.doctor() + " on "
                    + appointments.say(a.startsAt().toInstant()) + ". To change it, use reference " + a.reference() + ".";
            try {
                sender.send(a.phone(), text);
            } catch (RuntimeException e) {
                LOG.error("could not send the reminder for {}", a.reference(), e); // and carry on with the rest
            }
        }
    }
}
