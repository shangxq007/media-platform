package com.example.platform.remoterender;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** Thin runtime host; canonical persistence and lifecycle stay in the platform. */
@SpringBootApplication(excludeName = "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration")
public class RemoteRenderWorkerApplication {
    public static void main(String[] args) {
        SpringApplication app = new SpringApplication(RemoteRenderWorkerApplication.class);
        app.addInitializers(context -> {
            Integer port = context.getEnvironment().getProperty("server.port", Integer.class);
            if (!Integer.valueOf(8090).equals(port)) {
                throw new IllegalStateException("Remote render worker requires server.port=8090");
            }
        });
        app.run(args);
    }
}
