package com.ngokaf;

import com.ngokaf.entity.Affectation;
import com.ngokaf.entity.Agence;
import com.ngokaf.entity.Lieu;
import com.ngokaf.entity.Role;
import com.ngokaf.entity.Utilisateur;
import com.ngokaf.repository.AffectationRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class AffectationRepositoryTest {

    private static final LocalDateTime INSTANT_RECHERCHE =
            LocalDateTime.of(2026, 6, 15, 12, 0);

    @PersistenceContext
    private EntityManager entityManager;

    @Autowired
    private AffectationRepository affectationRepository;

    @Test
    void findByUtilisateur_IdRetourneToutesLesAffectationsDuBonUtilisateur() {
        Utilisateur utilisateur = persisteUtilisateur();
        Utilisateur autreUtilisateur = persisteUtilisateur();
        Role roleStock = persisteRole("AGENT_STOCK");
        Role roleEnregistrement = persisteRole("AGENT_ENREGISTREMENT");

        Affectation premiere = persisteAffectation(
                utilisateur, roleStock, null, "ACTIF", null, null);
        Affectation deuxieme = persisteAffectation(
                utilisateur, roleEnregistrement, null, "INACTIF", null, null);
        persisteAffectation(autreUtilisateur, roleStock, null, "ACTIF", null, null);
        entityManager.flush();

        assertThat(affectationRepository.findByUtilisateur_Id(utilisateur.getId()))
                .extracting(Affectation::getId)
                .containsExactlyInAnyOrder(premiere.getId(), deuxieme.getId());
    }

    @Test
    void findByUtilisateur_IdAndStatutFiltreSelonLeStatutDemande() {
        Utilisateur utilisateur = persisteUtilisateur();
        Utilisateur autreUtilisateur = persisteUtilisateur();
        Role role = persisteRole("AGENT_STOCK");

        Affectation active = persisteAffectation(
                utilisateur, role, null, "ACTIF", null, null);
        persisteAffectation(utilisateur, role, null, "INACTIF", null, null);
        persisteAffectation(autreUtilisateur, role, null, "ACTIF", null, null);
        entityManager.flush();

        assertThat(affectationRepository.findByUtilisateur_IdAndStatut(
                utilisateur.getId(), "ACTIF"))
                .extracting(Affectation::getId)
                .containsExactly(active.getId());
    }

    @Test
    void findByAgence_IdRetourneUniquementLesAffectationsDeCetteAgence() {
        Utilisateur utilisateur = persisteUtilisateur();
        Role role = persisteRole("AGENT_STOCK");
        Agence agenceDemandee = persisteAgence();
        Agence autreAgence = persisteAgence();

        Affectation attendue = persisteAffectation(
                utilisateur, role, agenceDemandee, "ACTIF", null, null);
        persisteAffectation(utilisateur, role, autreAgence, "ACTIF", null, null);
        persisteAffectation(utilisateur, role, null, "ACTIF", null, null);
        entityManager.flush();

        assertThat(affectationRepository.findByAgence_Id(agenceDemandee.getId()))
                .extracting(Affectation::getId)
                .containsExactly(attendue.getId());
    }

    @Test
    void findByRole_IdRetourneUniquementLesAffectationsDeCeRole() {
        Utilisateur utilisateur = persisteUtilisateur();
        Role roleDemande = persisteRole("AGENT_STOCK");
        Role autreRole = persisteRole("RESPONSABLE_AGENCE");

        Affectation attendue = persisteAffectation(
                utilisateur, roleDemande, null, "ACTIF", null, null);
        persisteAffectation(utilisateur, autreRole, null, "ACTIF", null, null);
        entityManager.flush();

        assertThat(affectationRepository.findByRole_Id(roleDemande.getId()))
                .extracting(Affectation::getId)
                .containsExactly(attendue.getId());
    }

    @Test
    void findValidesAInclutUneDateDeDebutEgaleAInstant() {
        Utilisateur utilisateur = persisteUtilisateur();
        Role role = persisteRole("AGENT_STOCK");
        Affectation debutantAInstant = persisteAffectation(
                utilisateur,
                role,
                null,
                "ACTIF",
                INSTANT_RECHERCHE,
                INSTANT_RECHERCHE.plusHours(1));
        entityManager.flush();

        assertThat(affectationRepository.findValidesA(
                utilisateur.getId(), "ACTIF", INSTANT_RECHERCHE))
                .extracting(Affectation::getId)
                .containsExactly(debutantAInstant.getId());
    }

    @Test
    void findValidesAExclutUneDateDeDebutPosterieureAInstant() {
        Utilisateur utilisateur = persisteUtilisateur();
        Role role = persisteRole("AGENT_STOCK");
        persisteAffectation(
                utilisateur,
                role,
                null,
                "ACTIF",
                INSTANT_RECHERCHE.plusSeconds(1),
                INSTANT_RECHERCHE.plusHours(1));
        entityManager.flush();

        assertThat(affectationRepository.findValidesA(
                utilisateur.getId(), "ACTIF", INSTANT_RECHERCHE))
                .extracting(Affectation::getId)
                .isEmpty();
    }

    @Test
    void findValidesAExclutUneDateDeFinEgaleAInstant() {
        Utilisateur utilisateur = persisteUtilisateur();
        Role role = persisteRole("AGENT_STOCK");
        persisteAffectation(
                utilisateur,
                role,
                null,
                "ACTIF",
                INSTANT_RECHERCHE.minusHours(1),
                INSTANT_RECHERCHE);
        entityManager.flush();

        assertThat(affectationRepository.findValidesA(
                utilisateur.getId(), "ACTIF", INSTANT_RECHERCHE))
                .extracting(Affectation::getId)
                .isEmpty();
    }

    @Test
    void findValidesAInclutUneDateDeFinNulle() {
        Utilisateur utilisateur = persisteUtilisateur();
        Role role = persisteRole("AGENT_STOCK");
        Affectation sansDateDeFin = persisteAffectation(
                utilisateur,
                role,
                null,
                "ACTIF",
                INSTANT_RECHERCHE.minusHours(1),
                null);
        entityManager.flush();

        assertThat(affectationRepository.findValidesA(
                utilisateur.getId(), "ACTIF", INSTANT_RECHERCHE))
                .extracting(Affectation::getId)
                .containsExactly(sansDateDeFin.getId());
    }

    @Test
    void findValidesAExclutUneDateDeDebutNulle() {
        Utilisateur utilisateur = persisteUtilisateur();
        Role role = persisteRole("AGENT_STOCK");
        persisteAffectation(
                utilisateur, role, null, "ACTIF", null, INSTANT_RECHERCHE.plusHours(1));
        entityManager.flush();

        assertThat(affectationRepository.findValidesA(
                utilisateur.getId(), "ACTIF", INSTANT_RECHERCHE))
                .extracting(Affectation::getId)
                .isEmpty();
    }

    @Test
    void findValidesAExclutLesAffectationsDUnAutreUtilisateurOuStatut() {
        Utilisateur utilisateur = persisteUtilisateur();
        Utilisateur autreUtilisateur = persisteUtilisateur();
        Role role = persisteRole("AGENT_STOCK");
        LocalDateTime dateDebut = INSTANT_RECHERCHE.minusHours(1);
        LocalDateTime dateFin = INSTANT_RECHERCHE.plusHours(1);

        Affectation attendue = persisteAffectation(
                utilisateur, role, null, "ACTIF", dateDebut, dateFin);
        persisteAffectation(autreUtilisateur, role, null, "ACTIF", dateDebut, dateFin);
        persisteAffectation(utilisateur, role, null, "INACTIF", dateDebut, dateFin);
        entityManager.flush();

        assertThat(affectationRepository.findValidesA(
                utilisateur.getId(), "ACTIF", INSTANT_RECHERCHE))
                .extracting(Affectation::getId)
                .containsExactly(attendue.getId());
    }

    private Utilisateur persisteUtilisateur() {
        Utilisateur utilisateur = new Utilisateur(
                "Nom",
                "Postnom",
                "Prenom",
                "0990000001",
                "affectation-repository-" + UUID.randomUUID() + "@example.test",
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

    private Affectation persisteAffectation(
            Utilisateur utilisateur,
            Role role,
            Agence agence,
            String statut,
            LocalDateTime dateDebut,
            LocalDateTime dateFin) {
        Affectation affectation = new Affectation(
                dateDebut, dateFin, statut, utilisateur, role, agence);
        entityManager.persist(affectation);
        return affectation;
    }
}
