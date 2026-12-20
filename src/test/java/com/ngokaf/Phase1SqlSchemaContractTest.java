package com.ngokaf;

import com.ngokaf.entity.Affectation;
import com.ngokaf.entity.Role;
import jakarta.persistence.Column;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.validation.constraints.NotNull;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.lang.reflect.Field;

import static org.assertj.core.api.Assertions.assertThat;

class Phase1SqlSchemaContractTest {

    @Test
    void schemaPrepareConserveLesRelationsEtReprendLesMappingsPhase1() throws IOException {
        String sql = Files.readString(
                Path.of("SCHEMA_AUTHENTIFICATION_MYSQL_BLOC_7_1_1.sql"),
                StandardCharsets.UTF_8);

        assertThat(sql.split("DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci", -1))
                .hasSize(6);
        assertThat(sql)
                .contains("COLLATE utf8mb4_0900_ai_ci")
                .contains("code VARCHAR(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NOT NULL")
                .contains("CONSTRAINT uk_role_code UNIQUE (code)")
                .contains("('ADMINISTRATEUR',")
                .contains("('AGENT_ENREGISTREMENT',")
                .contains("('AGENT_STOCK',")
                .contains("('RESPONSABLE_AGENCE',")
                .contains("date_debut DATETIME(6) NOT NULL")
                .contains("FOREIGN KEY (id_role) REFERENCES role (id_role)")
                .contains("FOREIGN KEY (id_utilisateur) REFERENCES utilisateur (id_utilisateur)")
                .doesNotContain("ALTER DATABASE");
    }

    @Test
    void defautCollationBaseEstUneInstructionDistincteEtExplicite() throws IOException {
        String sql = Files.readString(
                Path.of("CONFIGURER_COLLATION_DEFAUT_GESTION_COLIS_MYSQL.sql"),
                StandardCharsets.UTF_8);

        assertThat(sql)
                .contains("ALTER DATABASE gestion_colis")
                .contains("COLLATE utf8mb4_0900_ai_ci")
                .contains("apres un audit en lecture seule des collations des tables")
                .contains("apres validation reussie de la migration metier sur MySQL 8 isole")
                .contains("avant le script")
                .doesNotContain("ALTER TABLE", "UPDATE ", "INSERT INTO", "DROP TABLE");
    }

    @Test
    void mappingsJpaCorrespondentAuxColonnesEtRelationsDuSchema() throws NoSuchFieldException {
        Field codeRole = Role.class.getDeclaredField("code");
        Column colonneCodeRole = codeRole.getAnnotation(Column.class);
        assertThat(colonneCodeRole.nullable()).isFalse();
        assertThat(colonneCodeRole.unique()).isTrue();
        assertThat(colonneCodeRole.length()).isEqualTo(50);

        Field dateDebut = Affectation.class.getDeclaredField("dateDebut");
        assertThat(dateDebut.getAnnotation(NotNull.class)).isNotNull();
        assertThat(dateDebut.getAnnotation(Column.class).nullable()).isFalse();

        Field dateFin = Affectation.class.getDeclaredField("dateFin");
        assertThat(dateFin.getAnnotation(Column.class).nullable()).isTrue();

        Field role = Affectation.class.getDeclaredField("role");
        assertThat(role.getAnnotation(ManyToOne.class).optional()).isFalse();
        assertThat(role.getAnnotation(JoinColumn.class).nullable()).isFalse();
    }

    @Test
    void migrationPrecontroleLesArbitragesAvantDeModifierLeSchema() throws IOException {
        String sql = Files.readString(
                Path.of("MIGRATION_PHASE_1_ROLE_COLLATION_AFFECTATION_MYSQL.sql"),
                StandardCharsets.UTF_8);

        assertThat(sql.split("CONVERT TO CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci", -1))
                .hasSize(6);
        assertThat(sql)
                .contains("WHERE date_debut IS NULL")
                .contains("chaque role historique exige un mapping explicite")
                .contains("plusieurs roles historiques ciblent le meme code")
                .contains("WHERE m.code IS NULL")
                .contains("emails_doubles")
                .contains("SET r.code = m.code")
                .contains("fk_affectation_role")
                .contains("MODIFY COLUMN date_debut DATETIME(6) NOT NULL")
                .doesNotContain("DELETE FROM", "DROP TABLE", "TRUNCATE TABLE");
    }

    @Test
    void controleCodeRoleCompareLesOctetsEtRefuseLaCasseMinuscule() throws IOException {
        String sql = Files.readString(
                Path.of("MIGRATION_PHASE_1_ROLE_COLLATION_AFFECTATION_MYSQL.sql"),
                StandardCharsets.UTF_8);

        // Les deux cotes sont binaires : seule la constante canonique en majuscules correspond.
        assertThat(sql)
                .contains("CAST(m.code AS BINARY) NOT IN (")
                .contains("CAST('ADMINISTRATEUR' AS BINARY)")
                .contains("CAST('AGENT_ENREGISTREMENT' AS BINARY)")
                .contains("CAST('AGENT_STOCK' AS BINARY)")
                .contains("CAST('RESPONSABLE_AGENCE' AS BINARY)")
                .doesNotContain("BINARY m.code", "BINARY '",
                        "CAST('administrateur' AS BINARY)");
    }

    @Test
    void migrationGardeToutesLesModificationsDansLeCallControleEtSeRelance() throws IOException {
        String sql = Files.readString(
                Path.of("MIGRATION_PHASE_1_ROLE_COLLATION_AFFECTATION_MYSQL.sql"),
                StandardCharsets.UTF_8);
        String debutProcedure = "CREATE PROCEDURE migration_phase1_ngokaf_role_collation_affectation_v2";
        String nomProcedure = "migration_phase1_ngokaf_role_collation_affectation_v2";
        int indexProcedure = sql.indexOf(debutProcedure);
        int finProcedure = sql.indexOf("END$$", indexProcedure) + "END$$".length();
        int indexCall = sql.indexOf("CALL " + nomProcedure + "(");
        int finCall = sql.indexOf(");", indexCall) + 2;

        assertThat(indexProcedure).isGreaterThanOrEqualTo(0);
        assertThat(finProcedure).isGreaterThan(indexProcedure);
        assertThat(indexCall).isGreaterThan(finProcedure);
        assertThat(finCall).isGreaterThan(indexCall);

        String avantProcedure = sql.substring(0, indexProcedure);
        String corpsProcedure = sql.substring(indexProcedure, finProcedure);
        String apresCall = sql.substring(finCall);

        assertThat(avantProcedure)
                .doesNotContain("ALTER DATABASE", "ALTER TABLE", "UPDATE role", "INSERT INTO role",
                        "CREATE TEMPORARY TABLE");
        assertThat(corpsProcedure.indexOf("-- FIN DU PRECONTROLE"))
                .isLessThan(corpsProcedure.indexOf("ALTER TABLE lieu"));
        assertThat(corpsProcedure)
                .contains("-- FIN DU PRECONTROLE")
                .contains("SIGNAL SQLSTATE '45000'")
                .contains("ALTER TABLE lieu")
                .contains("UPDATE role r")
                .contains("INSERT INTO role (code, libelle, description)")
                .doesNotContain("ALTER DATABASE");
        assertThat(apresCall)
                .doesNotContain("ALTER DATABASE", "ALTER TABLE", "UPDATE role", "INSERT INTO role")
                .contains("DROP PROCEDURE IF EXISTS " + nomProcedure);
        assertThat(sql)
                .contains("DROP PROCEDURE IF EXISTS preflight_migration_phase1_ngokaf")
                .contains("DROP PROCEDURE IF EXISTS " + nomProcedure);
    }
}
