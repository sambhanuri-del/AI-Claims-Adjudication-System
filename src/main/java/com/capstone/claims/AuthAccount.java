package com.capstone.claims;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "auth_accounts")
class AuthAccount {
    @Id
    @Column(length = 32, nullable = false)
    private String username;

    @Column(name = "password_hash", length = 100, nullable = false)
    private String passwordHash;

    protected AuthAccount() {}

    String username() { return username; }

    String passwordHash() { return passwordHash; }
}
