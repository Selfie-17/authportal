package com.selva.authportal;

import com.selva.authportal.config.JacksonConfig;
import com.selva.authportal.dto.StudentReportEmailRequest;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/** A field that a client leaves out keeps the default written in the request class. */
class RequestDefaultsTest {

    @Test
    void missingFieldsKeepTheirDefaults() {
        JsonMapper.Builder builder = JsonMapper.builder();
        new JacksonConfig().keepRequestDefaults().customize(builder);
        var request = builder.build().readValue("{\"studentId\":\"N210001\",\"week\":\"1\"}", StudentReportEmailRequest.class);
        assertThat(request.getReportFormat()).isEqualTo("html");
        assertThat(request.isForceResend()).isFalse();
    }
}
