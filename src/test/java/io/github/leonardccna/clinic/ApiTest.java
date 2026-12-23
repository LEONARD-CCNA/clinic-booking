package io.github.leonardccna.clinic;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** The same rules seen from outside: paths, sign-in, and what errors look like. */
@SpringBootTest(properties = {"clinic.staff.password=test", "clinic.reminder-check=1h", "spring.profiles.active=test"})
@AutoConfigureMockMvc
@Import(ClinicTest.Setup.class)
class ApiTest {
    @Autowired MockMvc web;
    @Autowired JdbcClient db;

    @BeforeEach
    void start() {
        for (String table : List.of("appointments", "time_off", "shifts", "doctors")) {
            db.sql("DELETE FROM " + table).update();
        }
        ClinicTest.Setup.CLOCK.set("2027-01-04T07:00");
    }

    static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
        return request.contentType(MediaType.APPLICATION_JSON).content(body);
    }

    static MockHttpServletRequestBuilder staff(MockHttpServletRequestBuilder request) {
        return request.with(httpBasic("reception", "test"));
    }

    String text(MockHttpServletRequestBuilder request, String path) throws Exception {
        return com.jayway.jsonpath.JsonPath.read(web.perform(request).andExpect(status().is2xxSuccessful()).andReturn().getResponse().getContentAsString(), path).toString();
    }

    String doctor() throws Exception {
        String id = text(staff(json(post("/api/staff/doctors"), "{\"name\":\"Dr Otieno Ouma\",\"speciality\":\"Dentist\"}")), "$.id");
        web.perform(staff(json(put("/api/staff/doctors/" + id + "/hours"), "{\"shifts\":[{\"day\":\"MONDAY\",\"from\":\"09:00\",\"to\":\"11:00\",\"slotMinutes\":40}]}")))
                .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)));
        return id;
    }

    static String booking(String doctor, String time) {
        return "{\"doctorId\":" + doctor + ",\"startsAt\":\"" + time + "\",\"patientName\":\"Musa Ali\",\"phone\":\"0712345678\"}";
    }

    @Test
    void bookMoveCancel() throws Exception {
        String d = doctor();
        web.perform(get("/api/doctors")).andExpect(jsonPath("$[0].name").value("Dr Otieno Ouma"));
        web.perform(get("/api/doctors/" + d + "/slots?days=1")).andExpect(jsonPath("$", hasSize(3))).andExpect(jsonPath("$[0].startsAt").value("2027-01-04T09:00:00+03:00"));
        String ref = text(json(post("/api/appointments"), booking(d, "2027-01-04T06:00:00Z")), "$.reference"); // 09:00 in Nairobi, written in UTC
        web.perform(json(post("/api/appointments"), booking(d, "2027-01-04T09:00:00+03:00"))).andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)).andExpect(jsonPath("$.detail").value("Monday 4 January at 09:00 isn't open. Someone may have just taken it; choose another time."));
        web.perform(json(post("/api/appointments/" + ref + "/move"), "{\"startsAt\":\"2027-01-04T10:20:00+03:00\"}")).andExpect(status().isOk());
        web.perform(staff(get("/api/staff/day"))).andExpect(jsonPath("$", hasSize(1))).andExpect(jsonPath("$[0].startsAt").value("2027-01-04T10:20:00+03:00"));
        web.perform(post("/api/appointments/" + ref + "/cancel")).andExpect(jsonPath("$.status").value("CANCELLED"));
        web.perform(staff(get("/api/staff/day?date=2027-01-04"))).andExpect(jsonPath("$", hasSize(0)));
        web.perform(get("/api/appointments/NOPE")).andExpect(status().isNotFound());
    }

    @Test
    void staffPathsNeedASignIn() throws Exception {
        String d = doctor();
        web.perform(get("/api/staff/day")).andExpect(status().isUnauthorized());
        web.perform(get("/api/staff/day").with(httpBasic("reception", "wrong"))).andExpect(status().isUnauthorized());
        web.perform(json(post("/api/staff/doctors"), "{\"name\":\"X\",\"speciality\":\"Y\"}")).andExpect(status().isUnauthorized());
        web.perform(json(put("/api/staff/doctors/" + d + "/hours"), "{\"shifts\":[]}")).andExpect(status().isUnauthorized());
        web.perform(json(post("/api/staff/appointments"), booking(d, "2027-01-04T09:00:00+03:00"))).andExpect(status().isUnauthorized());
        web.perform(staff(get("/application.yml"))).andExpect(status().isForbidden());
    }

    @Test
    void badRequestsSayWhatIsWrong() throws Exception {
        String d = doctor();
        web.perform(json(post("/api/appointments"), "{\"doctorId\":" + d + ",\"patientName\":\" \",\"phone\":\"0712345678\"}")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields[*].field", hasItem("startsAt"))).andExpect(jsonPath("$.fields[*].field", hasItem("patientName"))).andExpect(jsonPath("$.fields[*].field", not(hasItem("phone"))));
        web.perform(json(post("/api/appointments"), "{nonsense")).andExpect(status().isBadRequest());
        web.perform(json(post("/api/appointments"), booking(d, "tomorrow"))).andExpect(status().isBadRequest());
        web.perform(json(post("/api/appointments"), booking(d, "2027-01-04T09:00:00+03:00").replace("0712345678", "12"))).andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("not a Kenyan mobile number")));
        web.perform(get("/api/doctors/" + d + "/slots?days=400")).andExpect(status().isBadRequest());
        web.perform(get("/api/doctors/999/slots")).andExpect(status().isNotFound());
        web.perform(staff(json(put("/api/staff/doctors/" + d + "/hours"), "{\"shifts\":[{\"day\":\"MONDAY\",\"from\":\"09:00\",\"to\":\"11:00\",\"slotMinutes\":1}]}"))).andExpect(status().isBadRequest());
    }

    @Test
    void thePageIsServedWithAPolicy() throws Exception {
        web.perform(get("/index.html")).andExpect(status().isOk()).andExpect(header().string("Content-Security-Policy", org.hamcrest.Matchers.containsString("default-src 'self'")));
        web.perform(get("/app.js")).andExpect(status().isOk());
    }
}
