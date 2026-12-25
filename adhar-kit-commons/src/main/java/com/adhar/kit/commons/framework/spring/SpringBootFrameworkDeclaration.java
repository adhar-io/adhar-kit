package com.adhar.kit.commons.framework.spring;

import com.adhar.kit.commons.framework.Framework;
import com.adhar.kit.commons.framework.FrameworkDetector;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringApplicationRunListener;

/**
 * Declares {@link Framework#SPRING_BOOT} to {@link FrameworkDetector} the moment a
 * {@link SpringApplication} starts.
 *
 * <p>Registered in {@code META-INF/spring.factories}, so Spring Boot instantiates it at the start
 * of every {@code SpringApplication.run(...)} (including {@code @SpringBootTest}), before any bean
 * exists. Outside Spring Boot nothing reads that file and this class is never loaded. This is the
 * evidence detection relies on for Spring Boot: the Spring Boot classes the kit brings to every
 * application are not.</p>
 */
public class SpringBootFrameworkDeclaration implements SpringApplicationRunListener {

    /**
     * Constructor signature Spring Boot uses for run listeners.
     *
     * @param application the starting application
     * @param args        the command-line arguments
     */
    public SpringBootFrameworkDeclaration(SpringApplication application, String[] args) {
        FrameworkDetector.declare(Framework.SPRING_BOOT);
    }
}
