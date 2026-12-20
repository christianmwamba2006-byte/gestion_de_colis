-- Migration de preparation pour la stabilisation de la Phase 1.
-- Cible: MySQL 8, base gestion_colis, schema d'authentification des cinq tables.
-- Ne pas executer sans revue de la correspondance et de la sortie des controles.
-- Les controles et toutes les DDL/DML metier sont dans une seule procedure.
-- Une erreur de precontrole termine le CALL avant la premiere DDL/DML metier.
-- Cette migration ne supprime aucune table, role, affectation, PK ou FK.
-- Elle n'invente aucune date: toute date_debut NULL bloque le precontrole.
-- Les autres domaines ne sont pas convertis: leur DDL et leurs uniques ne sont
-- pas versionnes dans le depot.

SET NAMES utf8mb4;
USE gestion_colis;

-- Associer chaque id_role historique a un code canonique apres revue humaine.
-- Ne jamais deduire un code d'un libelle inconnu.
-- Si role est vide, garder le tableau vide: les quatre references seront inserees.
-- Pour une base peuplee, remplacer JSON_ARRAY() par les lignes revues, par ex.:
-- JSON_ARRAY(JSON_OBJECT('id_role', 12, 'code', 'ADMINISTRATEUR'),
--            JSON_OBJECT('id_role', 18, 'code', 'AGENT_STOCK'))
SET @ngokaf_phase1_role_code_map = JSON_ARRAY();

-- Si un lancement precedent s'est arrete au CALL, ceci retire son helper avant
-- la recreation. Le helper n'existe que pour executer cette migration.
DROP PROCEDURE IF EXISTS preflight_migration_phase1_ngokaf;
DROP PROCEDURE IF EXISTS migration_phase1_ngokaf_role_collation_affectation_v2;

DELIMITER $$
CREATE PROCEDURE migration_phase1_ngokaf_role_collation_affectation_v2(
    IN p_role_code_map JSON
)
MODIFIES SQL DATA
BEGIN
    DECLARE nombre BIGINT DEFAULT 0;

    -- PRECONTROLE: aucune DDL/DML metier ne doit preceder la fin de ce bloc.
    IF DATABASE() IS NULL OR DATABASE() <> 'gestion_colis' THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'Precontrole arrete: selectionner la base gestion_colis.';
    END IF;

    SELECT COUNT(*) INTO nombre
    FROM information_schema.tables
    WHERE table_schema = DATABASE()
      AND table_name IN ('lieu', 'utilisateur', 'role', 'agence', 'affectation');
    IF nombre <> 5 THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'Precontrole arrete: le schema des cinq tables attendu est absent.';
    END IF;

    SELECT COUNT(*) INTO nombre
    FROM information_schema.columns
    WHERE table_schema = DATABASE()
      AND table_name = 'role'
      AND column_name = 'code';
    IF nombre <> 0 THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'Precontrole arrete: role.code existe deja; migration non applicable.';
    END IF;

    SELECT COUNT(*) INTO nombre
    FROM information_schema.columns
    WHERE table_schema = DATABASE()
      AND table_name = 'affectation'
      AND column_name = 'date_debut';
    IF nombre <> 1 THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'Precontrole arrete: colonne affectation.date_debut introuvable.';
    END IF;

    IF p_role_code_map IS NULL OR JSON_TYPE(p_role_code_map) <> 'ARRAY' THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'Precontrole arrete: fournir un tableau JSON de correspondances.';
    END IF;

    -- Affiche les associations soumises pour faciliter leur revue.
    SELECT r.id_role, r.libelle, m.code AS code_propose,
           COUNT(a.id_affectation) AS nombre_affectations
    FROM role r
    LEFT JOIN JSON_TABLE(
        p_role_code_map,
        '$[*]' COLUMNS (
            id_role BIGINT PATH '$.id_role' ERROR ON EMPTY ERROR ON ERROR,
            code VARCHAR(50) PATH '$.code' ERROR ON EMPTY ERROR ON ERROR
        )
    ) AS m ON m.id_role = r.id_role
    LEFT JOIN affectation a ON a.id_role = r.id_role
    GROUP BY r.id_role, r.libelle, m.code
    ORDER BY r.id_role;

    SELECT id_affectation, id_utilisateur, id_role, date_fin
    FROM affectation
    WHERE date_debut IS NULL
    ORDER BY id_affectation;

    SELECT CONVERT(email USING utf8mb4) COLLATE utf8mb4_0900_ai_ci AS email_cible,
           COUNT(*) AS occurrences
    FROM utilisateur
    GROUP BY CONVERT(email USING utf8mb4) COLLATE utf8mb4_0900_ai_ci
    HAVING COUNT(*) > 1;

    SELECT COUNT(*) INTO nombre
    FROM (
        SELECT id_role
        FROM JSON_TABLE(
            p_role_code_map,
            '$[*]' COLUMNS (
                id_role BIGINT PATH '$.id_role' ERROR ON EMPTY ERROR ON ERROR,
                code VARCHAR(50) PATH '$.code' ERROR ON EMPTY ERROR ON ERROR
            )
        ) AS map_ids
        GROUP BY id_role
        HAVING COUNT(*) > 1
    ) AS ids_doubles;
    IF nombre <> 0 THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'Precontrole arrete: un id_role est mappe plusieurs fois.';
    END IF;

    SELECT COUNT(*) INTO nombre
    FROM role r
    LEFT JOIN JSON_TABLE(
        p_role_code_map,
        '$[*]' COLUMNS (
            id_role BIGINT PATH '$.id_role' ERROR ON EMPTY ERROR ON ERROR,
            code VARCHAR(50) PATH '$.code' ERROR ON EMPTY ERROR ON ERROR
        )
    ) AS m ON m.id_role = r.id_role
    WHERE m.id_role IS NULL;
    IF nombre <> 0 THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'Precontrole arrete: chaque role historique exige un mapping explicite.';
    END IF;

    SELECT COUNT(*) INTO nombre
    FROM JSON_TABLE(
        p_role_code_map,
        '$[*]' COLUMNS (
            id_role BIGINT PATH '$.id_role' ERROR ON EMPTY ERROR ON ERROR,
            code VARCHAR(50) PATH '$.code' ERROR ON EMPTY ERROR ON ERROR
        )
    ) AS m
    LEFT JOIN role r ON r.id_role = m.id_role
    WHERE r.id_role IS NULL;
    IF nombre <> 0 THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'Precontrole arrete: le mapping contient un id_role absent.';
    END IF;

    SELECT COUNT(*) INTO nombre
    FROM JSON_TABLE(
        p_role_code_map,
        '$[*]' COLUMNS (
            id_role BIGINT PATH '$.id_role' ERROR ON EMPTY ERROR ON ERROR,
            code VARCHAR(50) PATH '$.code' ERROR ON EMPTY ERROR ON ERROR
        )
    ) AS m
    WHERE m.code IS NULL
       OR CAST(m.code AS BINARY) NOT IN (
        CAST('ADMINISTRATEUR' AS BINARY),
        CAST('AGENT_ENREGISTREMENT' AS BINARY),
        CAST('AGENT_STOCK' AS BINARY),
        CAST('RESPONSABLE_AGENCE' AS BINARY)
    );
    IF nombre <> 0 THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'Precontrole arrete: le mapping contient un code inconnu ou non canonique.';
    END IF;

    SELECT COUNT(*) INTO nombre
    FROM (
        SELECT code COLLATE utf8mb4_0900_ai_ci AS code_normalise
        FROM JSON_TABLE(
            p_role_code_map,
            '$[*]' COLUMNS (
                id_role BIGINT PATH '$.id_role' ERROR ON EMPTY ERROR ON ERROR,
                code VARCHAR(50) PATH '$.code' ERROR ON EMPTY ERROR ON ERROR
            )
        ) AS map_codes
        GROUP BY code COLLATE utf8mb4_0900_ai_ci
        HAVING COUNT(*) > 1
    ) AS codes_doubles;
    IF nombre <> 0 THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'Precontrole arrete: plusieurs roles historiques ciblent le meme code.';
    END IF;

    SELECT COUNT(*) INTO nombre
    FROM affectation
    WHERE date_debut IS NULL;
    IF nombre <> 0 THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'Precontrole arrete: des dates de debut NULL exigent un arbitrage; aucune date ne sera inventee.';
    END IF;

    SELECT COUNT(*) INTO nombre
    FROM (
        SELECT CONVERT(email USING utf8mb4) COLLATE utf8mb4_0900_ai_ci AS email_normalise
        FROM utilisateur
        GROUP BY CONVERT(email USING utf8mb4) COLLATE utf8mb4_0900_ai_ci
        HAVING COUNT(*) > 1
    ) AS emails_doubles;
    IF nombre <> 0 THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'Precontrole arrete: la nouvelle collation ferait entrer des emails en collision.';
    END IF;

    -- Le DDL source ne connait qu'une contrainte UNIQUE textuelle: utilisateur.email.
    -- Tout index UNIQUE additionnel doit etre examine avant conversion.
    SELECT COUNT(DISTINCT CONCAT(table_name, ':', index_name)) INTO nombre
    FROM information_schema.statistics
    WHERE table_schema = DATABASE()
      AND table_name IN ('lieu', 'utilisateur', 'role', 'agence', 'affectation')
      AND non_unique = 0
      AND index_name <> 'PRIMARY'
      AND NOT (table_name = 'utilisateur' AND index_name = 'uk_utilisateur_email');
    IF nombre <> 0 THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'Precontrole arrete: une contrainte UNIQUE non prevue requiert une revue de collisions.';
    END IF;

    SELECT COUNT(DISTINCT index_name) INTO nombre
    FROM information_schema.statistics
    WHERE table_schema = DATABASE()
      AND table_name = 'utilisateur'
      AND index_name = 'uk_utilisateur_email'
      AND non_unique = 0;
    IF nombre <> 1 THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'Precontrole arrete: la contrainte unique utilisateur.email attendue est absente.';
    END IF;

    SELECT COUNT(DISTINCT CONCAT(table_name, ':', constraint_name)) INTO nombre
    FROM information_schema.key_column_usage
    WHERE table_schema = DATABASE()
      AND (
          (table_name = 'agence' AND constraint_name = 'fk_agence_lieu'
              AND column_name = 'id_lieu' AND referenced_table_name = 'lieu'
              AND referenced_column_name = 'id_lieu')
          OR (table_name = 'affectation' AND constraint_name = 'fk_affectation_utilisateur'
              AND column_name = 'id_utilisateur' AND referenced_table_name = 'utilisateur'
              AND referenced_column_name = 'id_utilisateur')
          OR (table_name = 'affectation' AND constraint_name = 'fk_affectation_role'
              AND column_name = 'id_role' AND referenced_table_name = 'role'
              AND referenced_column_name = 'id_role')
          OR (table_name = 'affectation' AND constraint_name = 'fk_affectation_agence'
              AND column_name = 'id_agence' AND referenced_table_name = 'agence'
              AND referenced_column_name = 'id_agence')
      );
    IF nombre <> 4 THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'Precontrole arrete: les cles etrangeres attendues doivent etre revues.';
    END IF;

    -- FIN DU PRECONTROLE: tous les cas a arbitrer ont ete rejetes.
    -- Les instructions suivantes restent dans ce CALL: un SIGNAL ne peut pas
    -- etre suivi d'une DDL/DML de migration par un client qui continue (--force).
    -- Le defaut de collation de la base est configure separement, hors migration.
    -- MySQL valide chaque DDL par commit implicite: une erreur technique apres
    -- ce point peut laisser une migration partielle, a examiner avant toute reprise.

    ALTER TABLE lieu
        CONVERT TO CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
    ALTER TABLE utilisateur
        CONVERT TO CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
    ALTER TABLE role
        CONVERT TO CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
    ALTER TABLE agence
        CONVERT TO CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
    ALTER TABLE affectation
        CONVERT TO CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

    ALTER TABLE role
        ADD COLUMN code VARCHAR(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL
        AFTER id_role;

    UPDATE role r
    JOIN JSON_TABLE(
        p_role_code_map,
        '$[*]' COLUMNS (
            id_role BIGINT PATH '$.id_role' ERROR ON EMPTY ERROR ON ERROR,
            code VARCHAR(50) PATH '$.code' ERROR ON EMPTY ERROR ON ERROR
        )
    ) AS m ON m.id_role = r.id_role
    SET r.code = m.code;

    INSERT INTO role (code, libelle, description)
    SELECT role_reference.code, role_reference.libelle, NULL
    FROM (
        SELECT 'ADMINISTRATEUR' AS code, 'Administrateur' AS libelle
        UNION ALL SELECT 'AGENT_ENREGISTREMENT', 'Agent d’enregistrement'
        UNION ALL SELECT 'AGENT_STOCK', 'Agent de stock'
        UNION ALL SELECT 'RESPONSABLE_AGENCE', 'Responsable d’agence'
    ) AS role_reference
    WHERE NOT EXISTS (
        SELECT 1 FROM role existant WHERE existant.code = role_reference.code
    );

    ALTER TABLE role
        MODIFY COLUMN code VARCHAR(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NOT NULL,
        ADD CONSTRAINT uk_role_code UNIQUE (code);

    ALTER TABLE affectation
        MODIFY COLUMN date_debut DATETIME(6) NOT NULL;
END$$
DELIMITER ;

CALL migration_phase1_ngokaf_role_collation_affectation_v2(
    @ngokaf_phase1_role_code_map
);

-- Sur succes et si le client poursuit apres un CALL en erreur, supprimer le helper.
-- Si le client s'arrete immediatement sur l'erreur, la prochaine tentative le
-- supprimera au debut via DROP PROCEDURE IF EXISTS.
DROP PROCEDURE IF EXISTS migration_phase1_ngokaf_role_collation_affectation_v2;
