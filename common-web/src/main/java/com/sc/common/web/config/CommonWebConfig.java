package com.sc.common.web.config;

import com.fasterxml.jackson.datatype.jsr310.deser.LocalDateDeserializer;
import com.fasterxml.jackson.datatype.jsr310.deser.LocalDateTimeDeserializer;
import com.fasterxml.jackson.datatype.jsr310.ser.LocalDateSerializer;
import com.fasterxml.jackson.datatype.jsr310.ser.LocalDateTimeSerializer;
import org.apache.ibatis.annotations.Mapper;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

@Configuration
@MapperScan(basePackages = "com.sc", annotationClass = Mapper.class)
public class CommonWebConfig implements WebMvcConfigurer {
    private final WebAuthInterceptor webAuthInterceptor;

    public CommonWebConfig(WebAuthInterceptor webAuthInterceptor) {
        this.webAuthInterceptor = webAuthInterceptor;
    }

    @Bean
    public Jackson2ObjectMapperBuilderCustomizer timeCustomizer() {
        DateTimeFormatter dt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
        DateTimeFormatter d = DateTimeFormatter.ofPattern("yyyy-MM-dd");
        return builder -> builder
                .serializerByType(LocalDateTime.class, new LocalDateTimeSerializer(dt))
                .serializerByType(LocalDate.class, new LocalDateSerializer(d))
                .deserializerByType(LocalDateTime.class, new LocalDateTimeDeserializer(dt))
                .deserializerByType(LocalDate.class, new LocalDateDeserializer(d));
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(webAuthInterceptor).addPathPatterns("/**");
    }
}
