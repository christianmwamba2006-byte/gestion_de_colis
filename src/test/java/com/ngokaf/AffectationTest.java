package com.ngokaf;

import com.ngokaf.entity.Affectation;
import com.ngokaf.entity.Agence;
import com.ngokaf.entity.Lieu;
import com.ngokaf.entity.Role;
import com.ngokaf.entity.Utilisateur;
import jakarta.validation.Validator;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.hibernate.exception.ConstraintViolationException;
import org.hibernate.proxy.HibernateProxy;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class AffectationTest {

    @PersistenceContext
    private EntityManager entityManager;

    @Autowired
    private Validator validator;

    @Test
    void persisteUneAffectationAvecUtilisateurRoleEtAgence() {
        Utilisateur utilisateur = persisteUtilisateur();
        Role role = persisteRole("AGENT_STOCK");
        Agence agence = persisteAgence();

        Affectation affectation = new Affectation(
                LocalDateTime.of(2026, 1, 10, 8, 0),
                LocalDateTime.of(2026, 12, 31, 18, 0),
                "ACTIF",
                utilisateur,
                role,
                agence);
        entityManager.persist(affectation);
        entityManager.flush();

        Long id = affectation.getId();
        entityManager.clear();
        Affectation persistee = entityManager.find(Affectation.class, id);

        assertThat(persistee).isNotNull();
        assertThat(persistee.getUtilisateur().getId()).isEqualTo(utilisateur.getId());
        assertThat(persistee.getRole().getId()).isEqualTo(role.getId());
        assertThat(persistee.getAgence().getId()).isEqualTo(agence.getId());
    }

    @Test
    void persisteUneAffectationAvecUneAgenceNulle() {
        Utilisateur utilisateur = persisteUtilisateur();
        Role role = persisteRole("ADMINISTRATEUR");

        Affectation affectation = new Affectation(
                LocalDateTime.of(2026, 1, 1, 0, 0), null, "ACTIF", utilisateur, role, null);
        entityManager.persist(affectation);
        entityManager.flush();

        Long id = affectation.getId();
        entityManager.clear();
        Affectation persistee = entityManager.find(Affectation.class, id);

        assertThat(persistee).isNotNull();
        assertThat(persistee.getAgence()).isNull();
    }

    @Test
    void conserveLesDatesDeDebutEtDeFin() {
        LocalDateTime dateDebut = LocalDateTime.of(2026, 2, 3, 9, 15, 30);
        LocalDateTime dateFin = LocalDateTime.of(2026, 11, 20, 17, 45, 0);
        Affectation affectation = new Affectation(
                dateDebut,
                dateFin,
                "ACTIF",
                persisteUtilisateur(),
                persisteRole("AGENT_ENREGISTREMENT"),
                null);
        entityManager.persist(affectation);
        entityManager.flush();

        Long id = affectation.getId();
        entityManager.clear();
        Affectation persistee = entityManager.find(Affectation.class, id);

        assertThat(persistee.getDateDebut()).isEqualTo(dateDebut);
        assertThat(persistee.getDateFin()).isEqualTo(dateFin);
    }

    @Test
    void conserveExactementLeStatutActif() {
        Affectation affectation = new Affectation(
                LocalDateTime.of(2026, 1, 1, 0, 0),
                null,
                "ACTIF",
                persisteUtilisateur(),
                persisteRole("RESPONSABLE_AGENCE"),
                persisteAgence());
        entityManager.persist(affectation);
        entityManager.flush();

        Long id = affectation.getId();
        entityManager.clear();
        Affectation persistee = entityManager.find(Affectation.class, id);

        assertThat(persistee.getStatut()).isEqualTo("ACTIF");
    }

    @Test
    void refuseUneAffectationSansUtilisateur() {
        Affectation affectation = new Affectation(
                LocalDateTime.of(2026, 1, 1, 0, 0), null, "ACTIF", null,
                persisteRole("AGENT_STOCK"), null);

        assertThatThrownBy(() -> {
            entityManager.persist(affectation);
            entityManager.flush();
        })
                .isInstanceOfSatisfying(
                        ConstraintViolationException.class,
                        exception -> {
                            assertThat(exception.getSQLState()).isEqualTo("23502");
                            assertThat(exception.getSQLException().getMessage())
                                    .contains("ID_UTILISATEUR");
                        });
    }

    @Test
    void refuseUneAffectationSansRole() {
        Affectation affectation = new Affectation(
                LocalDateTime.of(2026, 1, 1, 0, 0), null, "ACTIF", persisteUtilisateur(), null, null);

        assertThatThrownBy(() -> {
            entityManager.persist(affectation);
            entityManager.flush();
        })
                .isInstanceOfSatisfying(
                        ConstraintViolationException.class,
                        exception -> {
                            assertThat(exception.getSQLState()).isEqualTo("23502");
                            assertThat(exception.getSQLException().getMessage())
                                    .contains("ID_ROLE");
                        });
    }

    @Test
    void compareCorrectementLesAffectationsTransitoires() {
        Affectation premiere = new Affectation(null, null, "ACTIF", null, null, null);
        Affectation deuxieme = new Affectation(null, null, "ACTIF", null, null, null);

        assertThat(premiere).isNotEqualTo(deuxieme);
        assertThat(premiere).isEqualTo(premiere);
        assertThat(deuxieme).isEqualTo(deuxieme);
    }

    @Test
    void refuseUneAffectationSansDateDeDebut() {
        Affectation affectation = new Affectation(
                null, null, "ACTIF", null, null, null);

        assertThat(validator.validate(affectation))
                .anySatisfy(violation -> assertThat(violation.getPropertyPath().toString())
                        .isEqualTo("dateDebut"));
    }

    @Test
    void compareDansLesDeuxSensUneAffectationEtSaVersionRechargee() {
        Affectation affectation = new Affectation(
                LocalDateTime.of(2026, 1, 1, 0, 0), null, "ACTIF", persisteUtilisateur(),
                persisteRole("AGENT_STOCK"), null);
        entityManager.persist(affectation);
        entityManager.flush();

        Long id = affectation.getId();
        entityManager.clear();
        Affectation rechargee = entityManager.find(Affectation.class, id);

        assertThat(rechargee).isNotNull();
        assertThat(rechargee).isNotSameAs(affectation);
        assertThat(affectation).isEqualTo(rechargee);
        assertThat(rechargee).isEqualTo(affectation);
    }

    @Test
    void compareDansLesDeuxSensUneAffectationEtSonProxy() {
        Affectation affectation = new Affectation(
                LocalDateTime.of(2026, 1, 1, 0, 0), null, "ACTIF", persisteUtilisateur(),
                persisteRole("ADMINISTRATEUR"), null);
        entityManager.persist(affectation);
        entityManager.flush();

        Long id = affectation.getId();
        entityManager.clear();
        Affectation proxy = entityManager.getReference(Affectation.class, id);

        assertThat(proxy).isNotSameAs(affectation);
        assertThat(proxy).isInstanceOf(HibernateProxy.class);
        assertThat(affectation).isEqualTo(proxy);
        assertThat(proxy).isEqualTo(affectation);
    }

    @Test
    void conserveLeHashCodeAvantEtApresPersistance() {
        Affectation affectation = new Affectation(
                LocalDateTime.of(2026, 1, 1, 0, 0), null, "ACTIF", persisteUtilisateur(),
                persisteRole("AGENT_ENREGISTREMENT"), null);
        int hashAvantPersistance = affectation.hashCode();

        entityManager.persist(affectation);
        assertThat(affectation.hashCode()).isEqualTo(hashAvantPersistance);

        entityManager.flush();
        assertThat(affectation.hashCode()).isEqualTo(hashAvantPersistance);
    }

    @Test
    void resteTrouvableDansUnHashSetApresPersistance() {
        Affectation affectation = new Affectation(
                LocalDateTime.of(2026, 1, 1, 0, 0), null, "ACTIF", persisteUtilisateur(),
                persisteRole("RESPONSABLE_AGENCE"), null);
        HashSet<Affectation> affectations = new HashSet<>();
        affectations.add(affectation);

        entityManager.persist(affectation);
        entityManager.flush();

        assertThat(affectations).contains(affectation);
    }

    private Utilisateur persisteUtilisateur() {
        String email = "affectation-" + UUID.randomUUID() + "@example.test";
        Utilisateur utilisateur = new Utilisateur(
                "Nom",
                "Postnom",
                "Prenom",
                "0990000001",
                email,
                "hash-test",
                "ACTIVE",
                LocalDateTime.of(2026, 1, 1, 0, 0));
        entityManager.persist(utilisateur);
        return utilisateur;
    }

    private Role persisteRole(String code) {
        Role role = new Role(code, "Role de test", null);
        entityManager.persist(role);
        return role;
    }

    private Agence persisteAgence() {
        Lieu lieu = new Lieu("Lubumbashi", "VILLE", null);
        entityManager.persist(lieu);

        Agence agence = new Agence(
                "Agence de test",
                "Adresse de test",
                "0990000002",
                "ACTIF",
                lieu);
        entityManager.persist(agence);
        return agence;
    }
}
