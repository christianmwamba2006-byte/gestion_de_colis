package com.ngokaf;

import com.ngokaf.entity.Affectation;
import com.ngokaf.entity.Role;
import com.ngokaf.entity.Utilisateur;
import com.ngokaf.repository.RoleRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class RoleTest {

    @PersistenceContext
    private EntityManager entityManager;

    @Autowired
    private RoleRepository roleRepository;

    @Test
    void persisteUnRoleAvecCode() {
        Role role = new Role("ADMINISTRATEUR", "Administrateur", "Accès complet");
        entityManager.persist(role);
        entityManager.flush();

        assertThat(role.getId()).isNotNull();
        assertThat(role.getCode()).isEqualTo("ADMINISTRATEUR");
        assertThat(role.getLibelle()).isEqualTo("Administrateur");
        assertThat(role.getDescription()).isEqualTo("Accès complet");
        
    }

    @Test
    void prepareLesQuatreCodesCanoniques() {
        List<String> codes = List.of(
                "ADMINISTRATEUR",
                "AGENT_ENREGISTREMENT",
                "AGENT_STOCK",
                "RESPONSABLE_AGENCE");

        for (String code : codes) {
            entityManager.persist(new Role(code, code, null));
        }
        entityManager.flush();

        assertThat(roleRepository.findAll())
                .extracting(Role::getCode)
                .containsExactlyInAnyOrderElementsOf(codes);
    }

    @Test
    void rechercheUnRoleParSonCode() {
        Role role = new Role("AGENT_STOCK", "Agent de stock", "Gestion des stocks");
        entityManager.persist(role);
        entityManager.flush();

        Role trouve = roleRepository.findByCode("AGENT_STOCK").orElse(null);
        assertThat(trouve).isNotNull();
        assertThat(trouve.getId()).isEqualTo(role.getId());
        assertThat(trouve.getLibelle()).isEqualTo("Agent de stock");
    }

    @Test
    void rejetteUnDoublonDeCode() {
        Role role1 = new Role("AGENT_ENREGISTREMENT", "Agent d'enregistrement", null);
        entityManager.persist(role1);
        entityManager.flush();

        Role role2 = new Role("AGENT_ENREGISTREMENT", "Autre", null);

        assertThatThrownBy(() -> {
            entityManager.persist(role2);
            entityManager.flush();
        })
                .isInstanceOfSatisfying(
                        ConstraintViolationException.class,
                        exception -> assertThat(exception.getSQLState()).isEqualTo("23505"));
    }

    @Test
    void exigeUnCodeObligatoire() {
        Role role = new Role(null, "Sans code", null);

        assertThatThrownBy(() -> {
            entityManager.persist(role);
            entityManager.flush();
        })
                .isInstanceOfSatisfying(
                        ConstraintViolationException.class,
                        exception -> assertThat(exception.getSQLState()).isEqualTo("23502"));
    }

    @Test
    void conserveLaRelationAffectationRole() {
        Utilisateur utilisateur = new Utilisateur(
                "Nom", "Postnom", "Prenom", "0990000001",
                "test@example.test", "hash", "ACTIVE", LocalDateTime.now());
        entityManager.persist(utilisateur);

        Role role = new Role("RESPONSABLE_AGENCE", "Responsable d'agence", null);
        entityManager.persist(role);
        entityManager.flush();

        Affectation affectation = new Affectation(
                LocalDateTime.of(2026, 1, 1, 0, 0), null, "ACTIF", utilisateur, role, null);
        entityManager.persist(affectation);
        entityManager.flush();

        assertThat(affectation.getRole()).isEqualTo(role);
        assertThat(affectation.getRole().getCode()).isEqualTo("RESPONSABLE_AGENCE");
    }
}
