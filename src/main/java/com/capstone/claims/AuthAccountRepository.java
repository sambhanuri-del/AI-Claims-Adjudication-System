package com.capstone.claims;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

interface AuthAccountRepository extends JpaRepository<AuthAccount, String> {
    @Transactional
    @Modifying
    @Query(value = "INSERT INTO auth_accounts (username,password_hash) VALUES (:username,:hash)", nativeQuery = true)
    void insert(@Param("username") String username,
                @Param("hash") String hash);
}
