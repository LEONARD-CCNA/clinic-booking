#!/usr/bin/env bash
# Starts the packaged program and uses it the way a patient and the front desk would.
set -euo pipefail
dir=$(mktemp -d)
jar=$(realpath target/clinic-booking.jar)
export CLINIC_STAFF_PASSWORD=smoke-test
at=http://localhost:8080/api
start() {
  (cd "$dir" && exec java -jar "$jar" --clinic.demo=true > log.txt 2>&1) &
  pid=$!
  for _ in $(seq 60); do curl -sf $at/clinic > /dev/null && return; sleep 0.5; done
  cat "$dir/log.txt"; exit 1
}
start
trap 'kill $pid 2> /dev/null || true' EXIT

doctor=$(curl -sf $at/doctors | jq '.[] | select(.speciality == "General practice").id')
slot=$(curl -sf "$at/doctors/$doctor/slots?days=14" | jq -r '.[-1].startsAt')
echo "booking $slot from 20 phones at once"
for i in $(seq 10 29); do
  curl -s -o "$dir/$i.json" -w '%{http_code}\n' -H 'Content-Type: application/json' $at/appointments \
    -d "{\"doctorId\":$doctor,\"startsAt\":\"$slot\",\"patientName\":\"Patient $i\",\"phone\":\"07123456$i\"}" > "$dir/$i.code" &
  jobs+=($!)
done
wait "${jobs[@]}"
cat "$dir"/*.code | sort | uniq -c
[ "$(cat "$dir"/*.code | grep -c 201)" = 1 ]
[ "$(cat "$dir"/*.code | grep -c 409)" = 19 ]

reference=$(cat "$dir"/??.json | jq -r '.reference // empty')
[ "$(curl -s -o /dev/null -w '%{http_code}' "$at/staff/day")" = 401 ]
curl -sf -u reception:smoke-test "$at/staff/day?date=${slot%%T*}" | jq -e --arg r "$reference" 'map(.reference) == [$r]'

echo "restarting: the booking has to still be there"
kill $pid; wait $pid || true
start
curl -sf $at/appointments/$reference | jq -e '.status == "BOOKED"'
curl -sf -X POST $at/appointments/$reference/cancel | jq -e '.status == "CANCELLED"'
curl -sf "$at/doctors/$doctor/slots?days=14" | jq -e --arg s "$slot" 'map(.startsAt) | index($s) != null'
echo "all good"
