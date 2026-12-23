CREATE TABLE doctors (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name       VARCHAR(100) NOT NULL,
    speciality VARCHAR(100) NOT NULL
);

-- When a doctor works, week after week. Days are 1 for Monday to 7 for Sunday.
CREATE TABLE shifts (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    doctor_id    BIGINT NOT NULL REFERENCES doctors (id),
    weekday      SMALLINT NOT NULL CHECK (weekday BETWEEN 1 AND 7),
    starts       TIME NOT NULL,
    ends         TIME NOT NULL,
    slot_minutes SMALLINT NOT NULL CHECK (slot_minutes BETWEEN 5 AND 240),
    CHECK (starts < ends)
);

CREATE TABLE time_off (
    id        BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    doctor_id BIGINT NOT NULL REFERENCES doctors (id),
    starts_at TIMESTAMP WITH TIME ZONE NOT NULL,
    ends_at   TIMESTAMP WITH TIME ZONE NOT NULL,
    reason    VARCHAR(200) NOT NULL,
    CHECK (starts_at < ends_at)
);

CREATE TABLE appointments (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    reference    VARCHAR(20) NOT NULL UNIQUE,
    doctor_id    BIGINT NOT NULL REFERENCES doctors (id),
    starts_at    TIMESTAMP WITH TIME ZONE NOT NULL,
    ends_at      TIMESTAMP WITH TIME ZONE NOT NULL,
    -- The same as starts_at while the appointment stands, and empty once it's cancelled. The
    -- constraint below ignores empty ones, so a cancelled time can be booked again.
    held_from    TIMESTAMP WITH TIME ZONE,
    patient_name VARCHAR(100) NOT NULL,
    phone        VARCHAR(20) NOT NULL,
    reason       VARCHAR(500),
    status       VARCHAR(20) NOT NULL,
    created_at   TIMESTAMP WITH TIME ZONE NOT NULL,
    reminded_at  TIMESTAMP WITH TIME ZONE,
    CONSTRAINT one_booking_per_time UNIQUE (doctor_id, held_from)
);

CREATE INDEX appointments_by_time ON appointments (starts_at);
CREATE INDEX appointments_by_phone ON appointments (phone);
