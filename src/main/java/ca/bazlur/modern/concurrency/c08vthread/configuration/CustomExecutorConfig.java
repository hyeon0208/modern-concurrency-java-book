package ca.bazlur.modern.concurrency.c08vthread.configuration;

import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration
@Profile("custom")
public class CustomExecutorConfig {

    @Bean
    public Executor customPlatformExecutor() {
        return Executors.newFixedThreadPool(4, runnable -> {
            Thread thread = new Thread(runnable, "custom-platform-");
            thread.setDaemon(true);
            return thread;
        });
    }
}