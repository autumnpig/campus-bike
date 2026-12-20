package cn.campusbike.identity.persistence;

public record AdminAccount(
    long id, String username, String passwordHash, String role, boolean enabled) {}
