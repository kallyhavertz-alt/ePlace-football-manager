package com.eplaceapi.eplace_backend;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.nio.file.Path;
import java.nio.file.Paths;

@Configuration
public class WebConfig implements WebMvcConfigurer {

    @Value("${app.upload.chat-dir:uploads/chat}")
    private String chatUploadDir;

    @Value("${app.upload.league-dir:uploads/leagues}")
    private String leagueUploadDir;

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        Path profileUploadDir = Paths.get("uploads/profiles").toAbsolutePath().normalize();
        String profileLocation = profileUploadDir.toUri().toString();
        if (!profileLocation.endsWith("/")) {
            profileLocation = profileLocation + "/";
        }

        registry.addResourceHandler("/uploads/profiles/**")
                .addResourceLocations(profileLocation);

        Path chatUploadRoot = Paths.get(chatUploadDir).toAbsolutePath().normalize();
        String chatLocation = chatUploadRoot.toUri().toString();
        if (!chatLocation.endsWith("/")) {
            chatLocation = chatLocation + "/";
        }

        registry.addResourceHandler("/uploads/chat/**")
                .addResourceLocations(chatLocation);

        Path leagueUploadRoot = Paths.get(leagueUploadDir).toAbsolutePath().normalize();
        String leagueLocation = leagueUploadRoot.toUri().toString();
        if (!leagueLocation.endsWith("/")) {
            leagueLocation = leagueLocation + "/";
        }

        registry.addResourceHandler("/uploads/leagues/**")
                .addResourceLocations(leagueLocation);

    }
}