package com.ledgerflow.idempotency;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

import java.util.Optional;
import java.util.UUID;

interface IdempotencyRepository extends Repository<IdempotencyRecord, UUID> {
    @Modifying
    @Query(value = """
            INSERT INTO public.idempotency_records (id, user_id, idempotency_key, request_hash)
            SELECT :id, u.id, :key, :hash FROM public.users u WHERE u.id = :userId
            ON CONFLICT (user_id, idempotency_key) DO NOTHING
            """, nativeQuery = true)
    int acquire(UUID id, UUID userId, String key, String hash);

    Optional<IdempotencyRecord> findByUserIdAndIdempotencyKey(UUID userId, String idempotencyKey);
}
