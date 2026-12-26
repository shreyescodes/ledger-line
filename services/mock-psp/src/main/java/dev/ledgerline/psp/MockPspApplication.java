package dev.ledgerline.psp;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * A simulated bank/PSP that can be told to misbehave. It keeps everything in memory: a restart
 * forgets every payment, which a real PSP never would.
 */
@SpringBootApplication
public class MockPspApplication {

    public static void main(String[] args) {
        SpringApplication.run(MockPspApplication.class, args);
    }
}
