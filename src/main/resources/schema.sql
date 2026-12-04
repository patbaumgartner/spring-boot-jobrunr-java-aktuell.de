CREATE TABLE IF NOT EXISTS demo_registration (
    id uuid PRIMARY KEY,
    lose_response boolean NOT NULL,
    preparations integer NOT NULL DEFAULT 0,
    ticket_no bigint
);

CREATE TABLE IF NOT EXISTS demo_ticket (
    registration_id uuid PRIMARY KEY REFERENCES demo_registration(id),
    ticket_no bigint GENERATED ALWAYS AS IDENTITY UNIQUE,
    spec_hash text NOT NULL,
    requests integer NOT NULL DEFAULT 1
);
