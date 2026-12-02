package dev.nagumalli.statemachine;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class ShipmentApiTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    private String create(String body) throws Exception {
        String res = mvc.perform(post("/shipments").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andExpect(header().string("ETag", "\"0\""))
                .andReturn().getResponse().getContentAsString();
        JsonNode node = json.readTree(res);
        return node.at("/entity/id").asText();
    }

    @Test
    void mapsEachFailureToAStatusThatTellsTheCallerWhatToDo() throws Exception {
        String id = create("{\"origin\":\"INMAA\"}");

        mvc.perform(post("/shipments/{id}/events/deliver", id))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.allowedEvents[0]").value("book"));

        mvc.perform(post("/shipments/{id}/events/book", id))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.title").value("GuardRejected"));

        mvc.perform(post("/shipments/{id}/events/book", id).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"destination\":\"NLRTM\",\"consignee\":\"Acme BV\"}").header("If-Match", "\"0\""))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"1\""))
                .andExpect(jsonPath("$.toState").value("BOOKED"));

        mvc.perform(post("/shipments/{id}/events/cancel", id).header("If-Match", "\"0\""))
                .andExpect(status().isPreconditionFailed());
    }
}
