package com.eplaceapi.eplace_backend;

import jakarta.transaction.Transactional;
import org.springframework.boot.SpringApplication;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;


@SpringBootApplication
@EnableScheduling
public class EplaceBackendApplication {
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }


    public static void main(String[] args) {
        SpringApplication.run(EplaceBackendApplication.class, args);
    }

    @Component
    public class ExpiredMessageCleanupJob {

        private final MessageRepository messageRepository;

        public ExpiredMessageCleanupJob(MessageRepository messageRepository) {
            this.messageRepository = messageRepository;
        }

        @Scheduled(fixedRate = 3_600_000)
        @Transactional
        public void purgeExpiredMessages() {
            messageRepository.deleteByExpiresAtIsNotNullAndExpiresAtBefore((LocalDateTime.now()));
        }
    }

    @Component
    public  class MatchSessionTimerScheduler {

        private final MatchSessionService matchSessionService;
        private final LeagueFixtureService leagueFixtureService;

        public MatchSessionTimerScheduler(
                MatchSessionService matchSessionService,
                LeagueFixtureService leagueFixtureService
        ) {
            this.matchSessionService = matchSessionService;
            this.leagueFixtureService = leagueFixtureService;
        }

        @Scheduled(fixedDelay = 1500000000)
        public void enforceMatchTimers() {
            matchSessionService.processExpiredTimers();
            leagueFixtureService.processExpiredRounds();
        }
    }



}
