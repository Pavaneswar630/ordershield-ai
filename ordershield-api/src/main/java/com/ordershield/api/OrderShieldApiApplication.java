package com.ordershield.api;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication(scanBasePackages = "com.ordershield")
@EnableScheduling
public class OrderShieldApiApplication {

    public static void main(String[] args) {
        SpringApplication.run(OrderShieldApiApplication.class, args);
    }
}
