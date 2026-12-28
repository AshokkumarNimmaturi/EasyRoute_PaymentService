package com.logistics.payment.config;

import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.lang.NonNull;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Ensures the isolated Payment Service PostgreSQL database (easyroute_payment_db) exists on startup.
 */
public class PaymentDatabaseInitializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    @Override
    public void initialize(@NonNull ConfigurableApplicationContext applicationContext) {
        Environment env = applicationContext.getEnvironment();

        String dbUrl = env.getProperty("spring.datasource.url", "jdbc:postgresql://localhost:5432/easyroute_payment_db");
        String username = env.getProperty("spring.datasource.username", "postgres");
        String password = env.getProperty("spring.datasource.password", "root");

        try {
            int doubleSlashIndex = dbUrl.indexOf("//");
            if (doubleSlashIndex == -1) {
                return;
            }
            int nextSlashIndex = dbUrl.indexOf("/", doubleSlashIndex + 2);
            if (nextSlashIndex == -1) {
                return;
            }

            String basePart = dbUrl.substring(0, nextSlashIndex);
            String dbNameAndParams = dbUrl.substring(nextSlashIndex + 1);
            int questionMarkIndex = dbNameAndParams.indexOf("?");
            String dbName = (questionMarkIndex != -1)
                    ? dbNameAndParams.substring(0, questionMarkIndex)
                    : dbNameAndParams;

            String masterUrl = basePart + "/postgres";
            if (questionMarkIndex != -1) {
                masterUrl += dbNameAndParams.substring(questionMarkIndex);
            }

            createDatabaseIfNotExist(masterUrl, username, password, dbName);
        } catch (Exception e) {
            System.err.println("PaymentDatabaseInitializer: Failed to auto-create database: " + e.getMessage());
        }
    }

    private void createDatabaseIfNotExist(String masterUrl, String username, String password, String dbName) {
        String checkQuery = "SELECT 1 FROM pg_database WHERE datname = ?";
        boolean dbExists = false;

        try (Connection conn = DriverManager.getConnection(masterUrl, username, password);
             PreparedStatement ps = conn.prepareStatement(checkQuery)) {
            ps.setString(1, dbName);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    dbExists = true;
                }
            }
        } catch (SQLException e) {
            System.err.println("PaymentDatabaseInitializer: Error checking database '" + dbName + "': " + e.getMessage());
        }

        if (!dbExists) {
            String createQuery = "CREATE DATABASE " + dbName;
            try (Connection conn = DriverManager.getConnection(masterUrl, username, password);
                 Statement stmt = conn.createStatement()) {
                stmt.executeUpdate(createQuery);
                System.out.println("PaymentDatabaseInitializer: Created isolated payment database '" + dbName + "'.");
            } catch (SQLException e) {
                System.err.println("PaymentDatabaseInitializer: Could not create database '" + dbName + "': " + e.getMessage());
            }
        }
    }
}
