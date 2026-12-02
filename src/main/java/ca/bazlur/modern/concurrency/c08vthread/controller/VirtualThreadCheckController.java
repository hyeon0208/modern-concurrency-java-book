package ca.bazlur.modern.concurrency.c08vthread.controller;

import ca.bazlur.modern.concurrency.c08vthread.component.AsyncThreadInspector;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.context.ApplicationContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class VirtualThreadCheckController {

    private static final String CUSTOM_BEAN_NAME = "customPlatformExecutor";

    private final ApplicationContext applicationContext;
    private final AsyncThreadInspector asyncThreadInspector;

    public VirtualThreadCheckController(ApplicationContext applicationContext,
                                        AsyncThreadInspector asyncThreadInspector) {
        this.applicationContext = applicationContext;
        this.asyncThreadInspector = asyncThreadInspector;
    }

    @GetMapping("/vt-check")
    public Map<String, Object> check() throws Exception {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("activeProfiles", applicationContext.getEnvironment().getActiveProfiles());
        result.put("http", describe(Thread.currentThread()));
        result.put("customExecutor", inspectCustomExecutor());
        result.put("asyncResult", asyncThreadInspector.describeAsync().get());
        result.put("hasApplicationTaskExecutorBean",
            applicationContext.containsBean("applicationTaskExecutor"));
        return result;
    }

    private Object inspectCustomExecutor() throws Exception {
        try {
            Executor executor = applicationContext.getBean(CUSTOM_BEAN_NAME, Executor.class);
            CompletableFuture<Map<String, Object>> future = new CompletableFuture<>();
            executor.execute(() -> future.complete(describe(Thread.currentThread())));
            return future.get();
        } catch (NoSuchBeanDefinitionException notFound) {
            return "no '" + CUSTOM_BEAN_NAME + "' bean (profile 'custom' inactive)";
        }
    }

    private static Map<String, Object> describe(Thread thread) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("name", thread.getName());
        info.put("isVirtual", thread.isVirtual());
        info.put("toString", thread.toString());
        return info;
    }
}
