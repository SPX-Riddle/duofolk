package com.duofolk.user;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class UserApplication {
    /**
     * Hikari pings a connection it lends out after it sat idle for 500 ms, which costs a request a database round
     * trip whenever requests are a second apart. Connections idle for up to this long are lent without the ping; the
     * pool's keepalive still checks idle connections in the background. Must be set before the pool class loads.
     */
    static final String ALIVE_BYPASS_MILLIS = "30000";

    public static void main(String[] args) {
        if (System.getProperty("com.zaxxer.hikari.aliveBypassWindowMs") == null) {
            System.setProperty("com.zaxxer.hikari.aliveBypassWindowMs", ALIVE_BYPASS_MILLIS);
        }
        SpringApplication.run(UserApplication.class, args);
    }
}
