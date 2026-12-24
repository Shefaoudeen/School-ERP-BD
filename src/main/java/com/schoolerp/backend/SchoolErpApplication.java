package com.schoolerp.backend;

import com.schoolerp.backend.common.DatabaseCertificate;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;

@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class) // no default generated user
public class SchoolErpApplication {
    public static void main(String[] args) {
        DatabaseCertificate.prepare();
        SpringApplication.run(SchoolErpApplication.class, args);
    }
}
