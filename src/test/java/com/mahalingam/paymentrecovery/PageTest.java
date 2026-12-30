package com.mahalingam.paymentrecovery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** A normal start, without the demo profile. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PageTest {

    @Autowired
    MockMvc mvc;

    @Test
    void pageOpensAndHasNoFieldsToTypeIn() throws Exception {
        String html = mvc.perform(get("/index.html"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(html).contains("checkout.razorpay.com");
        // Razorpay gets a made-up phone number and is told not to save cards.
        assertThat(html).contains("contact: \"+919977665544\"", "remember_customer: false");
        // The only input is the "drop webhooks" checkbox.
        assertThat(html).containsOnlyOnce("<input").contains("type=\"checkbox\"").doesNotContain("<textarea");
    }

    @Test
    void demoPathsDoNotExist() throws Exception {
        mvc.perform(get("/api/demo")).andExpect(status().isNotFound());
        mvc.perform(get("/api/demo/orders")).andExpect(status().isNotFound());
        mvc.perform(get("/api/demo/issues")).andExpect(status().isNotFound());
        mvc.perform(put("/api/demo/drop-webhooks").param("on", "true")).andExpect(status().isNotFound());
        mvc.perform(post("/api/demo/run-job")).andExpect(status().isNotFound());
    }
}
