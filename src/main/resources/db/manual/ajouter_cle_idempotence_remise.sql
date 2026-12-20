ALTER TABLE remise_colis
    ADD COLUMN cle_idempotence VARCHAR(100)
        CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL;

UPDATE remise_colis
SET cle_idempotence = CONCAT('LEGACY_REMISE_', id_remise)
WHERE cle_idempotence IS NULL;

ALTER TABLE remise_colis
    MODIFY COLUMN cle_idempotence VARCHAR(100)
        CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NOT NULL;

ALTER TABLE remise_colis
    ADD CONSTRAINT uk_remise_colis_cle_idempotence UNIQUE (cle_idempotence);
