package com.selva.authportal.testsupport;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.mock.env.MockEnvironment;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestIsolationGuardTest {

    private static final AtomicBoolean BEAN_CREATED = new AtomicBoolean();

    static class Probe {
        @Bean
        Object connectionStandIn() {
            BEAN_CREATED.set(true);
            return new Object();
        }
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {
            "",
            "jdbc:mysql://db.example.invalid:33306/authportal_test",
            "jdbc:mysql://127.0.0.1.example.invalid:33306/authportal_test",
            "jdbc:mysql://127.0.0.1:33306,db.example.invalid:3306/authportal_test",
            "jdbc:mysql://user@db.example.invalid:33306/authportal_test",
            "jdbc:mysql://127.0.0.1:3306/authportal_test",
            "jdbc:mysql://127.0.0.1:33306/authportal",
            "jdbc:mysql:loadbalance://127.0.0.1:33306/authportal_test"
    })
    void refusesAnythingButTheDisposableDatabase(String url) {
        assertThatThrownBy(() -> TestIsolationGuard.requireLocalTestDatabase("url", url))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining("example.invalid");
    }

    @Test
    void acceptsTheDisposableDatabase() {
        assertThatCode(() -> TestIsolationGuard.requireLocalTestDatabase("url",
                "jdbc:mysql://127.0.0.1:33306/authportal_test_1?useSSL=false")).doesNotThrowAnyException();
    }

    @Test
    void refusesConfiguredExternalServices() {
        var env = new MockEnvironment()
                .withProperty("spring.datasource.url", "jdbc:mysql://127.0.0.1:33306/authportal_test")
                .withProperty("spring.mail.password", "something");
        assertThatThrownBy(() -> TestIsolationGuard.check(env)).hasMessageContaining("spring.mail.password");
    }

    @Test
    void stopsASpringApplicationBeforeAnyBeanIsCreated() {
        assertThatThrownBy(() -> new SpringApplicationBuilder(Probe.class).web(WebApplicationType.NONE)
                .run("--spring.datasource.url=jdbc:mysql://db.example.invalid:3306/live"))
                .hasMessageContaining("Tests refused to start");
        assertThat(BEAN_CREATED).isFalse();
    }
}
