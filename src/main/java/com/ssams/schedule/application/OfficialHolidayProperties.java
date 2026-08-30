package com.ssams.schedule.application;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.net.URI;
import java.time.Duration;

@Validated
@ConfigurationProperties(prefix = "ssams.schedule.official-holiday")
public class OfficialHolidayProperties {

    private String serviceKey = "";

    @NotNull
    private URI endpoint = URI.create(
            "https://apis.data.go.kr/B090041/openapi/service/SpcdeInfoService/getRestDeInfo"
    );

    @Min(1)
    private int yearsAhead = 1;

    @NotNull
    private Duration connectTimeout = Duration.ofSeconds(3);

    @NotNull
    private Duration requestTimeout = Duration.ofSeconds(10);

    public String getServiceKey() {
        return serviceKey;
    }

    public void setServiceKey(String serviceKey) {
        this.serviceKey = serviceKey == null ? "" : serviceKey;
    }

    public URI getEndpoint() {
        return endpoint;
    }

    public void setEndpoint(URI endpoint) {
        this.endpoint = endpoint;
    }

    public int getYearsAhead() {
        return yearsAhead;
    }

    public void setYearsAhead(int yearsAhead) {
        this.yearsAhead = yearsAhead;
    }

    public Duration getConnectTimeout() {
        return connectTimeout;
    }

    public void setConnectTimeout(Duration connectTimeout) {
        this.connectTimeout = connectTimeout;
    }

    public Duration getRequestTimeout() {
        return requestTimeout;
    }

    public void setRequestTimeout(Duration requestTimeout) {
        this.requestTimeout = requestTimeout;
    }
}
