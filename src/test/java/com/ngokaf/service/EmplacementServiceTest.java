package com.ngokaf.service;

import com.ngokaf.entity.*;
import com.ngokaf.repository.JournalAuditRepository;
import com.ngokaf.repository.MouvementStockRepository;
import com.ngokaf.repository.RoleRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import org.mockito.ArgumentCaptor;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class EmplacementServiceTest {

    @PersistenceContext
    private EntityManager entityManager;

    @Autowired
    private EmplacementService emplacementService;

    @Autowired
    private MouvementStockRepository mouvementStockRepository;

    @Autowired
    private RoleRepository roleRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @SpyBean
    private JournalAuditRepository journalAuditRepository;

    @AfterEach
    void nettoyerContexteAuthentification() {
        SecurityContextHolder.clearContext();
        reset(journalAuditRepository);
    }

    @Test
    void creeUnEmplacementActifEtAuditeLaCreation() {
        Fixture fixture = creerFixture();
        authentifier(fixture.email());

        Emplacement emplacement = emplacementService.creer(
                fixture.agenceId(), "DEPOT-01", "Réception", "Information privée à exclure");
        entityManager.flush();

        assertThat(emplacement.getId()).isNotNull();
        assertThat(emplacement.getStatut()).isEqualTo(StatutEmplacement.ACTIF);
        assertThat(emplacement.getAgence().getId()).isEqualTo(fixture.agenceId());
        entityManager.clear();
        Emplacement enregistre = entityManager.find(Emplacement.class, emplacement.getId());
        assertThat(enregistre).isNotNull();
        assertThat(enregistre.getCodeEmplacement()).isEqualTo("DEPOT-01");
        assertThat(audits(emplacement.getId(), TypeActionAudit.CREATION)).hasSize(1);
        JournalAudit audit = audits(emplacement.getId(), TypeActionAudit.CREATION).get(0);
        assertThat(audit.getUtilisateur().getId()).isEqualTo(fixture.utilisateurId());
        assertThat(audit.getNouvelleValeur())
                .contains("DEPOT-01", "Réception", "descriptionPresente=true")
                .doesNotContain("Information privée à exclure");
    }

    @Test
    void refuseUneAgenceInexistanteEtLesDonneesInvalides() {
        Fixture fixture = creerFixture();
        authentifier(fixture.email());

        assertThatThrownBy(() -> emplacementService.creer(
                Long.MAX_VALUE, "DEPOT-01", "Réception", null))
                .isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> emplacementService.creer(
                fixture.agenceId(), " ", "Réception", null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> emplacementService.creer(
                fixture.agenceId(), "DEPOT-01", " ".repeat(101), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> emplacementService.creer(
                fixture.agenceId(), "C".repeat(51), "Réception", null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(entityManager.createQuery(
                        "select count(e) from Emplacement e where e.agence.id = :agenceId",
                        Long.class)
                .setParameter("agenceId", fixture.agenceId())
                .getSingleResult()).isZero();
        verify(journalAuditRepository, never()).save(any(JournalAudit.class));
    }

    @Test
    void imposeLuniciteDansUneAgenceMaisAutoriseLeMemeCodeDansUneAutre() {
        Fixture fixture = creerFixture();
        authentifier(fixture.email());

        Emplacement premier = emplacementService.creer(
                fixture.agenceId(), "DEPOT-01", "Premier", null);
        assertThatThrownBy(() -> emplacementService.creer(
                fixture.agenceId(), "DEPOT-01", "Doublon", null))
                .isInstanceOf(IllegalArgumentException.class);

        Emplacement autreAgence = emplacementService.creer(
                fixture.autreAgenceId(), "DEPOT-01", "Autre agence", null);
        entityManager.flush();

        assertThat(autreAgence.getId()).isNotEqualTo(premier.getId());
        assertThat(entityManager.createQuery(
                "select count(e) from Emplacement e where e.codeEmplacement = 'DEPOT-01'",
                Long.class).getSingleResult()).isEqualTo(2L);
    }

    @Test
    void consulteParIdentifiantAgenceStatutEtCodeSansAuditerLesLectures() {
        Fixture fixture = creerFixture();
        authentifier(fixture.email());
        Emplacement actif = emplacementService.creer(
                fixture.agenceId(), "A-01", "Actif", null);
        Emplacement second = emplacementService.creer(
                fixture.agenceId(), "A-02", "Second", null);
        emplacementService.desactiver(second.getId());
        long auditsAvantLecture = entityManager.createQuery(
                "select count(j) from JournalAudit j where j.entiteCible = 'Emplacement'",
                Long.class).getSingleResult();

        assertThat(emplacementService.consulter(actif.getId()).getId()).isEqualTo(actif.getId());
        assertThat(emplacementService.listerParAgence(fixture.agenceId()))
                .extracting(Emplacement::getId)
                .containsExactly(actif.getId(), second.getId());
        assertThat(emplacementService.listerActifsParAgence(fixture.agenceId()))
                .extracting(Emplacement::getId)
                .containsExactly(actif.getId());
        assertThat(emplacementService.rechercherParCode(fixture.agenceId(), "A-01").getId())
                .isEqualTo(actif.getId());
        assertThatThrownBy(() -> emplacementService.consulter(Long.MAX_VALUE))
                .isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> emplacementService.rechercherParCode(
                fixture.agenceId(), "ABSENT"))
                .isInstanceOf(EntityNotFoundException.class);
        assertThat(entityManager.createQuery(
                "select count(j) from JournalAudit j where j.entiteCible = 'Emplacement'",
                Long.class).getSingleResult()).isEqualTo(auditsAvantLecture);
    }

    @Test
    void autoriseUnAgentDeStockDansSonAgenceEtLeRefuseDansUneAutre() {
        Fixture fixture = creerFixture();
        authentifier(fixture.email());
        Agence agenceNonAffectee = persisterAgenceNonAffectee();

        assertThat(emplacementService.listerParAgence(fixture.agenceId())).isEmpty();
        assertThatThrownBy(() -> emplacementService.listerParAgence(agenceNonAffectee.getId()))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void autoriseUnAgentDeStockAConsulterUneAgenceInactive() {
        Fixture fixture = creerFixture();
        authentifier(fixture.email());
        Emplacement emplacement = emplacementService.creer(
                fixture.agenceId(), "INACTIVE-01", "Emplacement", null);
        Agence agence = entityManager.find(Agence.class, fixture.agenceId());
        agence.setStatut("INACTIVE");
        entityManager.flush();

        assertThat(emplacementService.consulter(emplacement.getId()).getId())
                .isEqualTo(emplacement.getId());
    }

    @Test
    void refuseLaCreationDansUneAgenceInactive() {
        Fixture fixture = creerFixture();
        authentifier(fixture.email());
        entityManager.find(Agence.class, fixture.agenceId()).setStatut("INACTIVE");
        entityManager.flush();

        assertThatThrownBy(() -> emplacementService.creer(
                fixture.agenceId(), "INACTIVE-01", "Emplacement", null))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void autoriseUnAdministrateurGlobalALireUneAgenceInactiveMaisPasAEcrire() {
        Fixture fixture = creerFixture("ADMINISTRATEUR", true);
        authentifier(fixture.email());
        Emplacement emplacement = emplacementService.creer(
                fixture.agenceId(), "ADMIN-01", "Emplacement", null);
        entityManager.find(Agence.class, fixture.agenceId()).setStatut("INACTIVE");
        entityManager.flush();

        assertThat(emplacementService.consulter(emplacement.getId()).getId())
                .isEqualTo(emplacement.getId());
        assertThatThrownBy(() -> emplacementService.creer(
                fixture.agenceId(), "ADMIN-02", "Nouvel emplacement", null))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void refuseLaGestionAuxRolesAutresQueStockEtAdministrateurGlobal() {
        Fixture agentEnregistrement = creerFixture("AGENT_ENREGISTREMENT", false);
        authentifier(agentEnregistrement.email());
        assertThatThrownBy(() -> emplacementService.creer(
                agentEnregistrement.agenceId(), "ENREG-01", "Emplacement", null))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> emplacementService.listerParAgence(
                agentEnregistrement.agenceId()))
                .isInstanceOf(AccessDeniedException.class);

        Fixture responsableAgence = creerFixture("RESPONSABLE_AGENCE", false);
        authentifier(responsableAgence.email());
        assertThatThrownBy(() -> emplacementService.creer(
                responsableAgence.agenceId(), "RESP-01", "Emplacement", null))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> emplacementService.listerParAgence(
                responsableAgence.agenceId()))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void modifieLesInformationsAutoriseesEtEnregistreLesAnciennesEtNouvellesValeurs() {
        Fixture fixture = creerFixture();
        authentifier(fixture.email());
        Emplacement emplacement = emplacementService.creer(
                fixture.agenceId(), "A-01", "Avant", "Description avant");

        Emplacement modifie = emplacementService.modifier(
                emplacement.getId(), fixture.agenceId(),
                "A-02", "Après", "Description privée après");
        entityManager.flush();

        assertThat(modifie.getId()).isEqualTo(emplacement.getId());
        assertThat(modifie.getAgence().getId()).isEqualTo(fixture.agenceId());
        assertThat(modifie.getCodeEmplacement()).isEqualTo("A-02");
        assertThat(modifie.getLibelle()).isEqualTo("Après");
        assertThat(modifie.getDescription()).isEqualTo("Description privée après");
        List<JournalAudit> audits = audits(modifie.getId(), TypeActionAudit.MODIFICATION);
        assertThat(audits).hasSize(1);
        assertThat(audits.get(0).getAncienneValeur()).contains("code=A-01", "libelle=Avant");
        assertThat(audits.get(0).getNouvelleValeur())
                .contains("code=A-02", "libelle=Après", "descriptionModifiee=true")
                .doesNotContain("Description privée après");
    }

    @Test
    void refuseLeChangementDagenceEtLeCodeDejaAttribue() {
        Fixture fixture = creerFixture();
        authentifier(fixture.email());
        Emplacement emplacement = emplacementService.creer(
                fixture.agenceId(), "A-01", "Premier", null);
        emplacementService.creer(fixture.agenceId(), "A-02", "Second", null);

        assertThatThrownBy(() -> emplacementService.modifier(
                emplacement.getId(), fixture.autreAgenceId(),
                "A-03", "Déplacement", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ne peut pas être modifiée");
        assertThatThrownBy(() -> emplacementService.modifier(
                emplacement.getId(), fixture.agenceId(),
                "A-02", "Code existant", null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(entityManager.find(Emplacement.class, emplacement.getId()).getAgence().getId())
                .isEqualTo(fixture.agenceId());
        assertThat(entityManager.find(Emplacement.class, emplacement.getId()).getCodeEmplacement())
                .isEqualTo("A-01");
        assertThat(audits(emplacement.getId(), TypeActionAudit.MODIFICATION)).isEmpty();
    }

    @Test
    void desactiveSansPerdreLeStockNiLesMouvementsEtRefuseUneSecondeDesactivation() {
        Fixture fixture = creerFixture();
        authentifier(fixture.email());
        Emplacement emplacement = emplacementService.creer(
                fixture.agenceId(), "A-01", "Actif", null);
        Colis colis = entityManager.find(Colis.class, fixture.colisId());
        Utilisateur utilisateur = entityManager.find(Utilisateur.class, fixture.utilisateurId());
        MouvementStock mouvement = new MouvementStock(
                5, TypeMouvement.ENTREE, null, colis, utilisateur,
                null, emplacement, null, null, UUID.randomUUID().toString(), LocalDateTime.now());
        entityManager.persist(mouvement);
        entityManager.flush();

        emplacementService.desactiver(emplacement.getId());
        entityManager.flush();

        assertThat(entityManager.find(Emplacement.class, emplacement.getId()).getStatut())
                .isEqualTo(StatutEmplacement.INACTIF);
        assertThat(mouvementStockRepository.findById(mouvement.getId())).isPresent();
        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                colis.getId(), emplacement.getId())).isEqualTo(5L);
        assertThat(audits(emplacement.getId(), TypeActionAudit.CHANGEMENT_STATUT)).hasSize(1);
        assertThatThrownBy(() -> emplacementService.desactiver(emplacement.getId()))
                .isInstanceOf(IllegalStateException.class);
        assertThat(audits(emplacement.getId(), TypeActionAudit.CHANGEMENT_STATUT)).hasSize(1);
    }

    @Test
    void refuseLesActionsDecritureSansActeurFiable() {
        Fixture fixture = creerFixture();
        SecurityContextHolder.clearContext();

        assertThatThrownBy(() -> emplacementService.creer(
                fixture.agenceId(), "A-01", "Sans acteur", null))
                .isInstanceOf(AccessDeniedException.class);

        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        "inconnu@example.test", "test", List.of()));
        assertThatThrownBy(() -> emplacementService.creer(
                fixture.agenceId(), "A-01", "Acteur inconnu", null))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(entityManager.createQuery(
                        "select count(e) from Emplacement e where e.agence.id = :agenceId",
                        Long.class)
                .setParameter("agenceId", fixture.agenceId())
                .getSingleResult()).isZero();
        verify(journalAuditRepository, never()).save(any(JournalAudit.class));
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void annuleLaCreationSiLaSauvegardeDeLauditEchoue() {
        TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
        Fixture fixture = transactionTemplate.execute(status -> creerFixture());
        authentifier(fixture.email());
        String code = "ROLLBACK-CREATION";

        doThrow(new IllegalStateException("Échec volontaire de l'audit."))
                .when(journalAuditRepository).save(any(JournalAudit.class));
        assertThatThrownBy(() -> emplacementService.creer(
                fixture.agenceId(), code, "Test rollback", null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Échec volontaire");

        ArgumentCaptor<JournalAudit> auditCapture = ArgumentCaptor.forClass(JournalAudit.class);
        verify(journalAuditRepository).save(auditCapture.capture());
        Long identifiantTente = auditCapture.getValue().getIdentifiantCible();
        Long emplacements = transactionTemplate.execute(status -> entityManager.createQuery(
                        "select count(e) from Emplacement e where e.id = :id",
                        Long.class)
                .setParameter("id", identifiantTente)
                .getSingleResult());
        Long audits = transactionTemplate.execute(status -> entityManager.createQuery(
                        "select count(j) from JournalAudit j where j.entiteCible = 'Emplacement' "
                                + "and j.identifiantCible = :id", Long.class)
                .setParameter("id", identifiantTente)
                .getSingleResult());

        assertThat(emplacements).isZero();
        assertThat(audits).isZero();
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void annuleLaDesactivationSiLaSauvegardeDeLauditEchoue() {
        TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
        Fixture fixture = transactionTemplate.execute(status -> creerFixture());
        authentifier(fixture.email());
        Long emplacementId = transactionTemplate.execute(status -> emplacementService.creer(
                fixture.agenceId(), "ROLLBACK-DESACTIVATION", "Test", null).getId());

        doThrow(new IllegalStateException("Échec volontaire de l'audit."))
                .when(journalAuditRepository).save(any(JournalAudit.class));
        assertThatThrownBy(() -> emplacementService.desactiver(emplacementId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Échec volontaire");

        StatutEmplacement statut = transactionTemplate.execute(status ->
                entityManager.find(Emplacement.class, emplacementId).getStatut());
        Long auditsStatut = transactionTemplate.execute(status -> entityManager.createQuery(
                        "select count(j) from JournalAudit j "
                                + "where j.entiteCible = 'Emplacement' "
                                + "and j.identifiantCible = :id "
                                + "and j.typeAction = :type", Long.class)
                .setParameter("id", emplacementId)
                .setParameter("type", TypeActionAudit.CHANGEMENT_STATUT)
                .getSingleResult());

        assertThat(statut).isEqualTo(StatutEmplacement.ACTIF);
        assertThat(auditsStatut).isZero();
    }

    private List<JournalAudit> audits(Long cibleId, TypeActionAudit typeAction) {
        return entityManager.createQuery(
                        "select j from JournalAudit j where j.entiteCible = 'Emplacement' "
                                + "and j.identifiantCible = :id and j.typeAction = :type",
                        JournalAudit.class)
                .setParameter("id", cibleId)
                .setParameter("type", typeAction)
                .getResultList();
    }

    private Fixture creerFixture() {
        return creerFixture("AGENT_STOCK", false);
    }

    private Fixture creerFixture(String roleCode, boolean affectationGlobale) {
        String suffix = UUID.randomUUID().toString();
        Lieu lieuUne = new Lieu("Lieu-" + suffix, "VILLE", null);
        Lieu lieuDeux = new Lieu("LieuDeux-" + suffix, "VILLE", null);
        entityManager.persist(lieuUne);
        entityManager.persist(lieuDeux);
        Agence agence = new Agence(
                "Agence-" + suffix, "Adresse", "0991000001", "ACTIVE", lieuUne);
        Agence autreAgence = new Agence(
                "Autre-" + suffix, "Adresse", "0991000002", "ACTIVE", lieuDeux);
        entityManager.persist(agence);
        entityManager.persist(autreAgence);

        Utilisateur utilisateur = new Utilisateur(
                "Nom", "Postnom", "Prenom", "0991000003",
                suffix + "@example.test", "hash-test", "ACTIF", LocalDateTime.now());
        entityManager.persist(utilisateur);
        Role role = obtenirOuCreerRole(roleCode);
        LocalDateTime dateDebutAffectation = LocalDateTime.of(2020, 1, 1, 0, 0);
        entityManager.persist(new Affectation(
                dateDebutAffectation, null, "ACTIF", utilisateur, role,
                affectationGlobale ? null : agence));
        if (!affectationGlobale) {
            entityManager.persist(new Affectation(
                    dateDebutAffectation, null, "ACTIF", utilisateur, role, autreAgence));
        }
        Contact contact = new Contact(
                "Contact", "Test", "0991000004", "Adresse", lieuUne);
        entityManager.persist(contact);
        TypeColis typeColis = new TypeColis("Type-" + suffix, null, "ACTIVE", null);
        entityManager.persist(typeColis);
        Expedition expedition = new Expedition(
                BigDecimal.ZERO, null, contact, agence, utilisateur, LocalDateTime.now());
        entityManager.persist(expedition);
        Colis colis = new Colis(
                "COLIS-" + suffix, "Carton", 10, null, "ENREGISTRE",
                LocalDateTime.now(), null, typeColis, expedition, lieuUne, contact, null);
        entityManager.persist(colis);
        entityManager.flush();

        return new Fixture(agence.getId(), autreAgence.getId(),
                utilisateur.getId(), utilisateur.getEmail(), colis.getId());
    }

    private Role obtenirOuCreerRole(String code) {
        return roleRepository.findByCode(code).orElseGet(() -> {
            Role role = new Role(code, code, null);
            entityManager.persist(role);
            return role;
        });
    }

    private Agence persisterAgenceNonAffectee() {
        Lieu lieu = new Lieu("Lieu-hors-affectation-" + UUID.randomUUID(), "VILLE", null);
        entityManager.persist(lieu);
        Agence agence = new Agence(
                "Agence-hors-affectation-" + UUID.randomUUID(),
                "Adresse", "0991000005", "ACTIVE", lieu);
        entityManager.persist(agence);
        entityManager.flush();
        return agence;
    }

    private void authentifier(String email) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(email, "test", List.of()));
    }

    private record Fixture(
            Long agenceId,
            Long autreAgenceId,
            Long utilisateurId,
            String email,
            Long colisId) {
    }
}
