# clinic-booking

Online booking for a small clinic. Patients see each doctor's open times, book one without an account, and move or cancel it with a reference like `K7MPX-4HWQD`. The front desk sets doctors' hours and days off, sees who is coming, and marks who came. Patients get one reminder the day before. Two people can never get the same time, even if they press Book in the same instant.

It's a Spring Boot 4 program in Java 21, with a small booking page. It keeps its data in a file, or in PostgreSQL.

![The booking page](docs/page.png)

## Try it

You need Java 21 and Maven.

```bash
mvn -q package
CLINIC_STAFF_PASSWORD=choose-one java -jar target/clinic-booking.jar --clinic.demo=true
```

Open http://localhost:8080. The demo setting adds three made-up doctors to an empty clinic.

The same thing from the command line:

```bash
curl 'localhost:8080/api/doctors/1/slots?from=2027-01-04&days=1'
```

```json
[{"startsAt":"2027-01-04T08:00:00+03:00","endsAt":"2027-01-04T08:20:00+03:00"}, ...]
```

```bash
curl localhost:8080/api/appointments -H 'Content-Type: application/json' -d '{
  "doctorId": 1, "startsAt": "2027-01-04T08:00:00+03:00",
  "patientName": "Achieng Odhiambo", "phone": "0712 345 678", "reason": "Checkup"}'
```

If someone else was quicker, the answer is a 409:

```json
{"detail":"Monday 4 January at 08:00 isn't open. Someone may have just taken it; choose another time.","status":409,"title":"Conflict"}
```

## The API

| For anyone | |
| --- | --- |
| `GET /api/doctors` | the doctors |
| `GET /api/doctors/{id}/slots?from=&days=` | open times, up to 31 days at once |
| `POST /api/appointments` | book |
| `GET /api/appointments/{reference}` | look one up |
| `POST /api/appointments/{reference}/move` | move to another open time |
| `POST /api/appointments/{reference}/cancel` | cancel |

| For staff, with a sign-in | |
| --- | --- |
| `POST /api/staff/doctors` | add a doctor |
| `GET`, `PUT /api/staff/doctors/{id}/hours` | weekly hours, several shifts a day, each with its own visit length |
| `POST /api/staff/doctors/{id}/time-off` | training, leave, a holiday |
| `GET /api/staff/day?date=` | everyone expected that day |
| `POST /api/staff/appointments` | book for someone who phoned or walked in |
| `POST /api/staff/appointments/{reference}/move`, `/cancel` | the same, with no time limit |
| `POST /api/staff/appointments/{reference}/attendance` | came, or didn't |

Errors use the standard problem form (RFC 9457), with a `detail` written for the person and, for bad input, the list of fields.

## The rules

They're in `application.yml`, and each can be set when starting the program:

- Patients book at least an hour ahead and up to 60 days ahead.
- One phone number can have three visits coming up, enough for a family but not enough to fill the clinic's day.
- Patients can move or cancel until two hours before. After that they have to call.
- A doctor can't be marked away while patients are booked then.
- Changing a doctor's hours keeps the visits already booked, and closes any new time that would touch one.
- Reminders go out 24 hours before. Whoever booked later than that doesn't get one.

All times are in the clinic's zone, Nairobi unless you change it. The booking page shows clinic time even on a phone that's set to another zone.

## How a double booking is prevented

Twice. First, each booking locks the doctor's row, checks that the time is still open, and writes the appointment, all in one transaction. Two bookings with the same doctor wait for each other, and bookings with different doctors don't.

Second, the table has a column that holds the start time while an appointment stands and is empty once it's cancelled, with a unique constraint on doctor and that column. So the database refuses a second booking even if the program has a bug, and a cancelled time can be booked again.

## What it doesn't do

- Reminders are written to the log. To send real ones, add a bean of type `Reminders.Sender` that calls your SMS service. If sending fails it's logged and not tried again.
- There's one staff sign-in, shared by the front desk, and no page for staff yet: they use the API.
- It doesn't limit how fast someone can try references. There are about 800 trillion of them, but put a rate limit in front before running it on the internet, and HTTPS too.
- It keeps names, phone numbers and reasons for visits. That's health information, so a real clinic has duties under the Data Protection Act before using something like this.

## Using PostgreSQL

```bash
SPRING_DATASOURCE_URL=jdbc:postgresql://localhost/clinic SPRING_DATASOURCE_USERNAME=clinic \
SPRING_DATASOURCE_PASSWORD=... java -jar target/clinic-booking.jar
```

## Tests

`mvn verify` runs them. They use a clock that the tests turn by hand, and one has fifty people book the same time at once. CI runs everything on H2 and again on PostgreSQL, then starts the packaged program, books one time from 20 phones, and restarts it to check that the booking is still there.

## Licence

MIT
