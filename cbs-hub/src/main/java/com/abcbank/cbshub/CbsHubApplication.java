package com.abcbank.cbshub;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class CbsHubApplication {
    public static void main(String[] args) {
        SpringApplication.run(CbsHubApplication.class, args);
    }
}
