package com.ngokaf.security;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.containsStringIgnoringCase;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CorsSecurityIntegrationTest {

    private static final String ORIGINE_VITE = "http://localhost:5173";
    private static final String ORIGINE_REFUSEE = "http://localhost:5174";
    private static final String EN_TETES_DEMANDE = "Content-Type,Accept,X-XSRF-TOKEN";

    @Autowired
    private MockMvc mockMvc;

    @Test
    void preflightAutoriseOrigineViteEtCredentials() throws Exception {
        mockMvc.perform(options("/api/auth/login")
                        .header("Origin", ORIGINE_VITE)
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", EN_TETES_DEMANDE))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", ORIGINE_VITE))
                .andExpect(header().string("Access-Control-Allow-Credentials", "true"))
                .andExpect(header().string("Access-Control-Max-Age", "1800"));
    }

    @Test
    void preflightRefuseUneOrigineNonAutorisee() throws Exception {
        mockMvc.perform(options("/api/auth/login")
                        .header("Origin", ORIGINE_REFUSEE)
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
    }

    @Test
    void preflightDeclareLesMethodesEtEnTetesAutorises() throws Exception {
        mockMvc.perform(options("/api/auth/login")
                        .header("Origin", ORIGINE_VITE)
                        .header("Access-Control-Request-Method", "PUT")
                        .header("Access-Control-Request-Headers", EN_TETES_DEMANDE))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Methods", allOf(
                        containsString("GET"),
                        containsString("POST"),
                        containsString("PUT"),
                        containsString("DELETE"),
                        containsString("OPTIONS"))))
                .andExpect(header().string("Access-Control-Allow-Headers", allOf(
                        containsStringIgnoringCase("Content-Type"),
                        containsStringIgnoringCase("Accept"),
                        containsStringIgnoringCase("X-XSRF-TOKEN"))));
    }

    @Test
    void protectionCsrfResteActivePourUneRequeteCrossOrigin() throws Exception {
        mockMvc.perform(post("/api/auth/login")
                        .header("Origin", ORIGINE_VITE)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isForbidden())
                .andExpect(header().string("Access-Control-Allow-Origin", ORIGINE_VITE));
    }

    @Test
    void routeProtegeeResteInaccessibleSansSession() throws Exception {
        mockMvc.perform(get("/api/auth/me")
                        .header("Origin", ORIGINE_VITE))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Access-Control-Allow-Origin", ORIGINE_VITE));
    }
}
