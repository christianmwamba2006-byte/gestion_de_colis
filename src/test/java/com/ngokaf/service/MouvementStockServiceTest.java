package com.ngokaf.service;

import com.ngokaf.entity.*;
import com.ngokaf.repository.MouvementStockRepository;
import com.ngokaf.repository.RoleRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class MouvementStockServiceTest {

    @PersistenceContext
    private EntityManager entityManager;

    @Autowired
    private MouvementStockService mouvementStockService;

    @Autowired
    private MouvementStockRepository mouvementStockRepository;

    @Autowired
    private EmplacementService emplacementService;

    @Autowired
    private RoleRepository roleRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @SpyBean
    private MouvementStockRepository mouvementStockRepositorySpy;

    @AfterEach
    void nettoyerContexteAuthentification() {
        SecurityContextHolder.clearContext();
        reset(mouvementStockRepositorySpy);
    }

    @Test
    void creeUneEntreeEtNeCreePasUnAuditRedondant() {
        Fixture fixture = creerFixture(10);
        authentifier(fixture.email());
        long auditsAvant = nombreAudits();

        MouvementStock mouvement = creer(
                TypeMouvement.ENTREE, fixture, 4,
                null, fixture.emplacementUnId(), "entree-" + UUID.randomUUID());
        entityManager.flush();

        assertThat(mouvement.getId()).isNotNull();
        assertThat(mouvement.getDateMouvement()).isNotNull();
        assertThat(mouvement.getUtilisateur().getId()).isEqualTo(fixture.utilisateurId());
        assertThat(mouvement.getEmplacementDepart()).isNull();
        assertThat(mouvement.getEmplacementArrivee().getId())
                .isEqualTo(fixture.emplacementUnId());
        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colisId(), fixture.emplacementUnId())).isEqualTo(4L);
        assertThat(nombreAudits()).isEqualTo(auditsAvant);
    }

    @Test
    void creeUneSortiePartielleEtRefuseUnSoldeInsuffisant() {
        Fixture fixture = creerFixture(10);
        authentifier(fixture.email());
        creer(TypeMouvement.ENTREE, fixture, 5,
                null, fixture.emplacementUnId(), "entree-" + UUID.randomUUID());

        MouvementStock sortie = creer(
                TypeMouvement.SORTIE, fixture, 3,
                fixture.emplacementUnId(), null, "sortie-" + UUID.randomUUID());

        assertThat(sortie.getEmplacementArrivee()).isNull();
        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colisId(), fixture.emplacementUnId())).isEqualTo(2L);
        assertThatThrownBy(() -> creer(
                TypeMouvement.SORTIE, fixture, 3,
                fixture.emplacementUnId(), null, "sortie-insuffisante-" + UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("insuffisant");
        assertThat(mouvementStockRepository.calculerSoldeGlobalGere(fixture.colisId()))
                .isEqualTo(2L);
    }

    @Test
    void creeUnDeplacementEtConserveLeSoldeGlobal() {
        Fixture fixture = creerFixture(10);
        authentifier(fixture.email());
        creer(TypeMouvement.ENTREE, fixture, 6,
                null, fixture.emplacementUnId(), "entree-" + UUID.randomUUID());

        MouvementStock deplacement = creer(
                TypeMouvement.DEPLACEMENT, fixture, 4,
                fixture.emplacementUnId(), fixture.emplacementDeuxId(),
                "deplacement-" + UUID.randomUUID());

        assertThat(deplacement.getEmplacementDepart().getId())
                .isEqualTo(fixture.emplacementUnId());
        assertThat(deplacement.getEmplacementArrivee().getId())
                .isEqualTo(fixture.emplacementDeuxId());
        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colisId(), fixture.emplacementUnId())).isEqualTo(2L);
        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colisId(), fixture.emplacementDeuxId())).isEqualTo(4L);
        assertThat(mouvementStockRepository.calculerSoldeGlobalGere(fixture.colisId()))
                .isEqualTo(6L);
    }

    @Test
    void refuseLesQuantitesEtLesCombinaisonsIncoherentes() {
        Fixture fixture = creerFixture(10);
        authentifier(fixture.email());

        assertThatThrownBy(() -> creer(TypeMouvement.ENTREE, fixture, null,
                null, fixture.emplacementUnId(), "null-" + UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> creer(TypeMouvement.ENTREE, fixture, 0,
                null, fixture.emplacementUnId(), "zero-" + UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> creer(TypeMouvement.ENTREE, fixture, -1,
                null, fixture.emplacementUnId(), "negatif-" + UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> creer(TypeMouvement.ENTREE, fixture, 1,
                fixture.emplacementUnId(), fixture.emplacementDeuxId(),
                "entree-forme-" + UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> creer(TypeMouvement.SORTIE, fixture, 1,
                null, null, "sortie-forme-" + UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> creer(TypeMouvement.DEPLACEMENT, fixture, 1,
                fixture.emplacementUnId(), null, "deplacement-forme-" + UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> creer(TypeMouvement.DEPLACEMENT, fixture, 1,
                fixture.emplacementUnId(), fixture.emplacementUnId(),
                "deplacement-meme-" + UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(mouvementStockRepository.findByColis_IdOrderByDateMouvementAscIdAsc(
                fixture.colisId())).isEmpty();
    }

    @Test
    void refuseUneDestinationInactiveMaisAutoriseUneSortieDUnEmplacementInactif() {
        Fixture fixture = creerFixture(10);
        authentifier(fixture.email());
        emplacementService.desactiver(fixture.emplacementUnId());

        assertThatThrownBy(() -> creer(TypeMouvement.ENTREE, fixture, 2,
                null, fixture.emplacementUnId(), "entree-inactive-" + UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("actif");

        Emplacement actif = emplacementService.creer(
                fixture.agenceId(), "ACTIF-" + UUID.randomUUID().toString().substring(0, 8),
                "Actif", null);
        creer(TypeMouvement.ENTREE, fixture, 5,
                null, actif.getId(), "entree-actif-" + UUID.randomUUID());
        emplacementService.desactiver(actif.getId());

        MouvementStock sortie = mouvementStockService.creer(
                TypeMouvement.SORTIE, fixture.colisId(), 5,
                actif.getId(), null, null, null, "sortie-inactive-" + UUID.randomUUID());

        assertThat(sortie.getId()).isNotNull();
        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colisId(), actif.getId())).isZero();
    }

    @Test
    void refuseUnDeplacementEntreAgencesDifferentesEtUnDeplacementSurPlace() {
        Fixture fixture = creerFixture(10);
        authentifier(fixture.email());
        creer(TypeMouvement.ENTREE, fixture, 5,
                null, fixture.emplacementUnId(), "entree-" + UUID.randomUUID());

        assertThatThrownBy(() -> creer(TypeMouvement.DEPLACEMENT, fixture, 1,
                fixture.emplacementUnId(), fixture.emplacementAutreAgenceId(),
                "autre-agence-" + UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("même agence");
        assertThatThrownBy(() -> creer(TypeMouvement.DEPLACEMENT, fixture, 1,
                fixture.emplacementUnId(), fixture.emplacementUnId(),
                "meme-emplacement-" + UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(mouvementStockRepository.calculerSoldeGlobalGere(fixture.colisId()))
                .isEqualTo(5L);
    }

    @Test
    void appliqueLaQuantiteMaximaleSurTousLesEmplacements() {
        Fixture fixture = creerFixture(5);
        authentifier(fixture.email());
        creer(TypeMouvement.ENTREE, fixture, 3,
                null, fixture.emplacementUnId(), "entree-1-" + UUID.randomUUID());
        creer(TypeMouvement.ENTREE, fixture, 2,
                null, fixture.emplacementDeuxId(), "entree-2-" + UUID.randomUUID());

        assertThat(mouvementStockRepository.calculerSoldeGlobalGere(fixture.colisId()))
                .isEqualTo(5L);
        assertThatThrownBy(() -> creer(TypeMouvement.ENTREE, fixture, 1,
                null, fixture.emplacementUnId(), "depassement-" + UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("quantité stockable");
        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colisId(), fixture.emplacementUnId())).isEqualTo(3L);
    }

    @Test
    void refuseLeParentMaisAutoriseUneUniteTerminaleAyantUnParent() {
        Fixture fixture = creerFixture(10);
        authentifier(fixture.email());
        Colis parent = creerColisLie(fixture, "PARENT-" + UUID.randomUUID(), 10, null);
        Colis enfant = creerColisLie(fixture, "ENFANT-" + UUID.randomUUID(), 4, parent);
        entityManager.flush();

        assertThatThrownBy(() -> mouvementStockService.creer(
                TypeMouvement.ENTREE, parent.getId(), 1, null,
                fixture.emplacementUnId(), null, null, "parent-" + UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("sous-colis");
        MouvementStock mouvementEnfant = mouvementStockService.creer(
                TypeMouvement.ENTREE, enfant.getId(), 4, null,
                fixture.emplacementUnId(), null, null, "enfant-" + UUID.randomUUID());

        assertThat(mouvementEnfant.getColis().getId()).isEqualTo(enfant.getId());
        assertThat(mouvementStockRepository.calculerSoldeGlobalGere(parent.getId())).isZero();
        assertThat(mouvementStockRepository.calculerSoldeGlobalGere(enfant.getId()))
                .isEqualTo(4L);
        assertThatThrownBy(() -> mouvementStockService.creer(
                TypeMouvement.ENTREE, enfant.getId(), 1, null,
                fixture.emplacementDeuxId(), null, null, "enfant-depasse-" + UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("quantité stockable");
    }

    @Test
    void gereLesClesIdempotenceEtCompareToutesLesDonneesMetier() {
        Fixture fixture = creerFixture(10);
        authentifier(fixture.email());
        String cle = "cle-" + UUID.randomUUID();

        MouvementStock premier = creer(
                TypeMouvement.ENTREE, fixture, 2,
                null, fixture.emplacementUnId(), cle);
        MouvementStock rejoue = creer(
                TypeMouvement.ENTREE, fixture, 2,
                null, fixture.emplacementUnId(), cle);

        assertThat(rejoue.getId()).isEqualTo(premier.getId());
        assertThat(mouvementStockRepository.findByColis_IdOrderByDateMouvementAscIdAsc(
                fixture.colisId())).hasSize(1);
        assertThatThrownBy(() -> creer(
                TypeMouvement.ENTREE, fixture, 3,
                null, fixture.emplacementUnId(), cle))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("autre commande");
        MouvementStock mouvementDistinct = creer(
                TypeMouvement.ENTREE, fixture, 2,
                null, fixture.emplacementUnId(), "cle-distincte-" + UUID.randomUUID());
        assertThat(mouvementDistinct.getId()).isNotEqualTo(premier.getId());
        assertThat(mouvementStockRepository.findByColis_IdOrderByDateMouvementAscIdAsc(
                fixture.colisId())).hasSize(2);
    }

    @Test
    void refuseUneCleIdempotenceAbsenteOuTropLongue() {
        Fixture fixture = creerFixture(10);
        authentifier(fixture.email());

        assertThatThrownBy(() -> mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colisId(), 1, null,
                fixture.emplacementUnId(), null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colisId(), 1, null,
                fixture.emplacementUnId(), null, null, " ".repeat(101)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(mouvementStockRepository.findByColis_IdOrderByDateMouvementAscIdAsc(
                fixture.colisId())).isEmpty();
    }

    @Test
    void refuseUneOperationTransportOuRemiseAssocieeAUnAutreColis() {
        Fixture fixture = creerFixture(10);
        authentifier(fixture.email());
        Colis autreColis = creerColisLie(
                fixture, "AUTRE-" + UUID.randomUUID(), 10, null);
        OperationColis operation = creerOperationPourColis(fixture, autreColis);
        RemiseColis remise = new RemiseColis(
                LocalDateTime.now(), 1, "Receptionnaire", "0992000009",
                null, entityManager.find(Utilisateur.class, fixture.utilisateurId()),
                autreColis, null, "stock-test-remise-" + UUID.randomUUID());
        entityManager.persist(remise);
        entityManager.flush();

        assertThatThrownBy(() -> mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colisId(), 1, null,
                fixture.emplacementUnId(), null, remise.getId(),
                "mauvaise-remise-" + UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ne concerne pas ce colis");
        assertThatThrownBy(() -> mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colisId(), 1, null,
                fixture.emplacementUnId(), operation.getId(), null,
                "mauvaise-operation-" + UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ne concerne pas ce colis");
        assertThat(mouvementStockRepository.findByColis_IdOrderByDateMouvementAscIdAsc(
                fixture.colisId())).isEmpty();
    }

    @Test
    void refuseLaCreationSansActeurAuthentifie() {
        Fixture fixture = creerFixture(10);
        SecurityContextHolder.clearContext();

        assertThatThrownBy(() -> mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colisId(), 1, null,
                fixture.emplacementUnId(), null, null, "sans-acteur-" + UUID.randomUUID()))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(mouvementStockRepository.findByColis_IdOrderByDateMouvementAscIdAsc(
                fixture.colisId())).isEmpty();
    }

    @Test
    void refuseLesEntreesEtSortiesHorsAgenceAffectee() {
        Fixture fixture = creerFixture(10);
        authentifier(fixture.email());
        Emplacement horsPerimetre = creerEmplacementHorsPerimetre(fixture);

        assertThatThrownBy(() -> mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colisId(), 1, null,
                horsPerimetre.getId(), null, null, "entree-hors-perimetre-" + UUID.randomUUID()))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> mouvementStockService.creer(
                TypeMouvement.SORTIE, fixture.colisId(), 1,
                horsPerimetre.getId(), null, null, null,
                "sortie-hors-perimetre-" + UUID.randomUUID()))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(mouvementStockRepository.findByColis_IdOrderByDateMouvementAscIdAsc(
                fixture.colisId())).isEmpty();
    }

    @Test
    void neCombinePasLeRoleEtLAgenceDeDeuxAffectationsDifferentes() {
        Fixture fixture = creerFixture(10);
        Utilisateur utilisateur = creerUtilisateurAvecRole(
                "AGENT_STOCK", entityManager.find(Agence.class, fixture.agenceId()));
        ajouterAffectation(
                utilisateur,
                "RESPONSABLE_AGENCE",
                entityManager.find(Agence.class, fixture.autreAgenceId()));
        entityManager.flush();
        authentifier(utilisateur.getEmail());

        assertThatThrownBy(() -> mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colisId(), 1, null,
                fixture.emplacementAutreAgenceId(), null, null,
                "role-agence-separes-" + UUID.randomUUID()))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void autoriseLAdministrateurGlobalASortirDuneAgenceInactiveMaisPasAEntrer() {
        Fixture fixture = creerFixture(10);
        Utilisateur administrateur = creerUtilisateurAvecRole("ADMINISTRATEUR", null);
        authentifier(administrateur.getEmail());

        MouvementStock mouvement = mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colisId(), 2, null,
                fixture.emplacementUnId(), null, null, "admin-actif-" + UUID.randomUUID());
        assertThat(mouvement.getId()).isNotNull();
        OperationColis operation = creerOperationPourColis(
                fixture,
                entityManager.find(Colis.class, fixture.colisId()),
                TypeOperation.EMBARQUEMENT,
                1,
                administrateur);

        entityManager.find(Agence.class, fixture.agenceId()).setStatut("INACTIVE");
        assertThatThrownBy(() -> mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colisId(), 1, null,
                fixture.emplacementUnId(), null, null, "admin-inactif-" + UUID.randomUUID()))
                .isInstanceOf(AccessDeniedException.class);

        MouvementStock sortie = mouvementStockService.creer(
                TypeMouvement.SORTIE, fixture.colisId(), 1,
                fixture.emplacementUnId(), null, operation.getId(), null,
                "admin-sortie-inactive-" + UUID.randomUUID());
        assertThat(sortie.getId()).isNotNull();
        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colisId(), fixture.emplacementUnId())).isEqualTo(1L);
        assertThat(mouvementStockRepository.findByColis_IdOrderByDateMouvementAscIdAsc(
                fixture.colisId())).hasSize(2);
    }

    @Test
    void refuseLesRolesSansDroitStock() {
        Fixture fixture = creerFixture(10);
        Agence agence = entityManager.find(Agence.class, fixture.agenceId());

        for (String codeRole : List.of("AGENT_ENREGISTREMENT", "RESPONSABLE_AGENCE")) {
            Utilisateur utilisateur = creerUtilisateurAvecRole(codeRole, agence);
            authentifier(utilisateur.getEmail());

            assertThatThrownBy(() -> mouvementStockService.creer(
                    TypeMouvement.ENTREE, fixture.colisId(), 1, null,
                    fixture.emplacementUnId(), null, null,
                    "role-refuse-" + UUID.randomUUID()))
                    .isInstanceOf(AccessDeniedException.class);
        }
        assertThat(mouvementStockRepository.findByColis_IdOrderByDateMouvementAscIdAsc(
                fixture.colisId())).isEmpty();
    }

    @Test
    void autoriseUneSortieDeTransportDansUneAgenceInactiveSelonLeSoldeDisponible() {
        Fixture fixture = creerFixture(10);
        authentifier(fixture.email());
        mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colisId(), 2, null,
                fixture.emplacementUnId(), null, null, "stock-initial-" + UUID.randomUUID());
        Colis colis = entityManager.find(Colis.class, fixture.colisId());
        Utilisateur utilisateur = entityManager.find(
                Utilisateur.class, fixture.utilisateurId());
        OperationColis sortieValide = creerOperationPourColis(
                fixture, colis, TypeOperation.EMBARQUEMENT, 1, utilisateur);
        OperationColis sortieInsuffisante = creerOperationPourColis(
                fixture, colis, TypeOperation.REEMBARQUEMENT, 2, utilisateur);
        entityManager.find(Agence.class, fixture.agenceId()).setStatut("INACTIVE");

        assertThatThrownBy(() -> mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colisId(), 1, null,
                fixture.emplacementUnId(), null, null,
                "entree-agence-inactive-" + UUID.randomUUID()))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(mouvementStockService.sortiesDisponibles(
                fixture.colisId(), Map.of(fixture.emplacementUnId(), 2))).isTrue();
        String cleSortie = "sortie-agence-inactive-" + UUID.randomUUID();
        MouvementStock sortie = mouvementStockService.creer(
                TypeMouvement.SORTIE, fixture.colisId(), 1,
                fixture.emplacementUnId(), null, sortieValide.getId(), null,
                cleSortie);
        MouvementStock rejouee = mouvementStockService.creer(
                TypeMouvement.SORTIE, fixture.colisId(), 1,
                fixture.emplacementUnId(), null, sortieValide.getId(), null,
                cleSortie);
        assertThat(sortie.getId()).isNotNull();
        assertThat(rejouee.getId()).isEqualTo(sortie.getId());
        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colisId(), fixture.emplacementUnId())).isEqualTo(1L);
        assertThatThrownBy(() -> mouvementStockService.creer(
                TypeMouvement.SORTIE, fixture.colisId(), 1,
                fixture.emplacementUnId(), null, sortieValide.getId(), null,
                "seconde-sortie-operation-" + UUID.randomUUID()))
                .isInstanceOf(AccessDeniedException.class);

        assertThatThrownBy(() -> mouvementStockService.creer(
                TypeMouvement.SORTIE, fixture.colisId(), 2,
                fixture.emplacementUnId(), null, sortieInsuffisante.getId(), null,
                "sortie-insuffisante-inactive-" + UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("insuffisant");
        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colisId(), fixture.emplacementUnId())).isEqualTo(1L);
        assertThat(mouvementStockRepository.findByColis_IdOrderByDateMouvementAscIdAsc(
                fixture.colisId())).hasSize(2);
    }

    @Test
    void refuseUneSortieInactiveQuandOperationEtEmplacementOntDesAgencesDistinctesAuMemeLieu() {
        Fixture fixture = creerFixture(10);
        Utilisateur administrateur = creerUtilisateurAvecRole("ADMINISTRATEUR", null);
        authentifier(administrateur.getEmail());

        Agence agenceOperation = entityManager.find(Agence.class, fixture.agenceId());
        Agence agenceSource = new Agence(
                "Agence-partagee-" + UUID.randomUUID(),
                "Adresse", telephoneTest(), "ACTIVE", agenceOperation.getLieu());
        entityManager.persist(agenceSource);
        Emplacement source = new Emplacement(
                "SHARED-" + UUID.randomUUID(), "Stock partagé", null,
                StatutEmplacement.ACTIF, agenceSource);
        entityManager.persist(source);
        entityManager.flush();
        mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colisId(), 1, null,
                source.getId(), null, null, "stock-partage-" + UUID.randomUUID());

        OperationColis operation = creerOperationPourColis(
                fixture,
                entityManager.find(Colis.class, fixture.colisId()),
                TypeOperation.EMBARQUEMENT,
                1,
                administrateur);
        agenceSource.setStatut("INACTIVE");

        assertThatThrownBy(() -> mouvementStockService.creer(
                TypeMouvement.SORTIE, fixture.colisId(), 1,
                source.getId(), null, operation.getId(), null,
                "sortie-agences-differentes-" + UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("agence de l'opération");
        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colisId(), source.getId())).isEqualTo(1L);
        assertThat(mouvementStockRepository
                .findByOperation_IdOrderByDateMouvementAscIdAsc(operation.getId()))
                .isEmpty();
    }

    @Test
    void refuseLesSortiesEnAgenceInactiveSansOperationDeTransportCoherente() {
        Fixture fixture = creerFixture(10);
        authentifier(fixture.email());
        mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colisId(), 3, null,
                fixture.emplacementUnId(), null, null,
                "stock-associations-" + UUID.randomUUID());

        Colis colis = entityManager.find(Colis.class, fixture.colisId());
        Utilisateur utilisateur = entityManager.find(
                Utilisateur.class, fixture.utilisateurId());
        OperationColis dechargement = creerOperationPourColis(
                fixture, colis, TypeOperation.DECHARGEMENT, 1, utilisateur);
        Colis autreColis = creerColisLie(
                fixture, "AUTRE-OP-" + UUID.randomUUID(), 10, null);
        OperationColis operationAutreColis = creerOperationPourColis(
                fixture, autreColis, TypeOperation.EMBARQUEMENT, 1, utilisateur);
        OperationColis operationQuantiteDifferente = creerOperationPourColis(
                fixture, colis, TypeOperation.EMBARQUEMENT, 2, utilisateur);
        String suffix = UUID.randomUUID().toString();
        Agence agenceSource = entityManager.find(Agence.class, fixture.agenceId());
        Agence agenceLieuArret = entityManager.find(Agence.class, fixture.autreAgenceId());
        Bus bus = new Bus("BUS-" + suffix.substring(0, 8), "Marque", "Modele", 20, "ACTIF");
        entityManager.persist(bus);
        Itineraire itineraire = new Itineraire("Itineraire-" + suffix, null, "ACTIF");
        entityManager.persist(itineraire);
        Transport transport = new Transport(
                "TRANSPORT-" + suffix, null, null, null, null, "EN_COURS",
                null, bus, itineraire, agenceSource, agenceSource);
        entityManager.persist(transport);
        TransportArret arretAutreLieu = new TransportArret(
                transport, agenceLieuArret.getLieu(), 1, TypeArret.INTERMEDIAIRE,
                null, null, null);
        entityManager.persist(arretAutreLieu);
        arretAutreLieu.enregistrerPassage(1, LocalDateTime.now());
        ColisTransport participation = new ColisTransport(
                colis, transport, arretAutreLieu, 1, null);
        entityManager.persist(participation);
        OperationColis operationLieuDepart = new OperationColis(
                TypeOperation.EMBARQUEMENT, 1, null, participation, utilisateur,
                agenceSource, arretAutreLieu, false, suffix, LocalDateTime.now());
        entityManager.persist(operationLieuDepart);
        entityManager.flush();
        Emplacement emplacementSource = entityManager.find(
                Emplacement.class, fixture.emplacementUnId());
        assertThat(operationLieuDepart.getAgence().getId())
                .isEqualTo(emplacementSource.getAgence().getId());
        assertThat(operationLieuDepart.getTransportArret().getLieu().getId())
                .isNotEqualTo(emplacementSource.getAgence().getLieu().getId());
        mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colisId(), 3, null,
                fixture.emplacementAutreAgenceId(), null, null,
                "stock-autre-agence-" + UUID.randomUUID());
        entityManager.find(Agence.class, fixture.agenceId()).setStatut("INACTIVE");
        entityManager.find(Agence.class, fixture.autreAgenceId()).setStatut("INACTIVE");

        assertThatThrownBy(() -> mouvementStockService.creer(
                TypeMouvement.SORTIE, fixture.colisId(), 1,
                fixture.emplacementUnId(), null, dechargement.getId(), null,
                "sortie-dechargement-inactif-" + UUID.randomUUID()))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> mouvementStockService.creer(
                TypeMouvement.SORTIE, fixture.colisId(), 1,
                fixture.emplacementUnId(), null, operationAutreColis.getId(), null,
                "sortie-autre-colis-inactif-" + UUID.randomUUID()))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> mouvementStockService.creer(
                TypeMouvement.SORTIE, fixture.colisId(), 1,
                fixture.emplacementUnId(), null, operationQuantiteDifferente.getId(), null,
                "sortie-quantite-differente-inactive-" + UUID.randomUUID()))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> mouvementStockService.creer(
                TypeMouvement.SORTIE, fixture.colisId(), 1,
                fixture.emplacementUnId(), null, operationLieuDepart.getId(), null,
                "sortie-autre-lieu-inactif-" + UUID.randomUUID()))
                .isInstanceOf(AccessDeniedException.class);

        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colisId(), fixture.emplacementUnId())).isEqualTo(3L);
        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colisId(), fixture.emplacementAutreAgenceId())).isEqualTo(3L);
        assertThat(mouvementStockRepository.findByColis_IdOrderByDateMouvementAscIdAsc(
                fixture.colisId())).hasSize(2);
    }

    @Test
    void refuseUneSortieTransportInactiveHorsPerimetre() {
        Fixture fixture = creerFixture(10);
        authentifier(fixture.email());
        mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colisId(), 2, null,
                fixture.emplacementUnId(), null, null,
                "stock-hors-perimetre-" + UUID.randomUUID());
        Utilisateur autreAgent = creerUtilisateurAvecRole(
                "AGENT_STOCK", entityManager.find(Agence.class, fixture.autreAgenceId()));
        OperationColis operation = creerOperationPourColis(
                fixture,
                entityManager.find(Colis.class, fixture.colisId()),
                TypeOperation.EMBARQUEMENT,
                1,
                autreAgent);
        entityManager.find(Agence.class, fixture.agenceId()).setStatut("INACTIVE");
        authentifier(autreAgent.getEmail());

        assertThatThrownBy(() -> mouvementStockService.creer(
                TypeMouvement.SORTIE, fixture.colisId(), 1,
                fixture.emplacementUnId(), null, operation.getId(), null,
                "sortie-hors-perimetre-inactive-" + UUID.randomUUID()))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colisId(), fixture.emplacementUnId())).isEqualTo(2L);
        assertThat(mouvementStockRepository.findByOperation_IdOrderByDateMouvementAscIdAsc(
                operation.getId())).isEmpty();
    }

    @Test
    void refuseLaConsultationDesSortiesDisponiblesHorsPerimetre() {
        Fixture fixture = creerFixture(10);
        authentifier(fixture.email());
        Emplacement horsPerimetre = creerEmplacementHorsPerimetre(fixture);

        assertThatThrownBy(() -> mouvementStockService.sortiesDisponibles(
                fixture.colisId(), Map.of(horsPerimetre.getId(), 1)))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void refuseLesSortiesDisponiblesSiUneAgenceDeLaDemandeEstHorsPerimetre() {
        Fixture fixture = creerFixture(10);
        authentifier(fixture.email());
        Emplacement horsPerimetre = creerEmplacementHorsPerimetre(fixture);

        assertThatThrownBy(() -> mouvementStockService.sortiesDisponibles(
                fixture.colisId(),
                Map.of(fixture.emplacementUnId(), 1, horsPerimetre.getId(), 1)))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void autoriseUnAdministrateurGlobalAConsulterLesSortiesDuneAgenceInactive() {
        Fixture fixture = creerFixture(10);
        authentifier(fixture.email());
        mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colisId(), 3, null,
                fixture.emplacementUnId(), null, null, "stock-admin-lecture-" + UUID.randomUUID());
        entityManager.find(Agence.class, fixture.agenceId()).setStatut("INACTIVE");
        Utilisateur administrateur = creerUtilisateurAvecRole("ADMINISTRATEUR", null);
        authentifier(administrateur.getEmail());

        assertThat(mouvementStockService.sortiesDisponibles(
                fixture.colisId(), Map.of(fixture.emplacementUnId(), 2))).isTrue();
    }

    @Test
    void protegeLaRechercheParCleEtAutoriseUneCleAbsenteAuthentifiee() {
        Fixture fixture = creerFixture(10);
        authentifier(fixture.email());
        String cle = "recherche-" + UUID.randomUUID();
        MouvementStock mouvement = mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colisId(), 1, null,
                fixture.emplacementUnId(), null, null, cle);
        Utilisateur autreAgent = creerUtilisateurAvecRole(
                "AGENT_STOCK", entityManager.find(Agence.class, fixture.autreAgenceId()));
        authentifier(autreAgent.getEmail());

        assertThatThrownBy(() -> mouvementStockService.rechercherParCleIdempotence(cle))
                .isInstanceOf(AccessDeniedException.class);

        SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> mouvementStockService.rechercherParCleIdempotence(cle))
                .isInstanceOf(AccessDeniedException.class);

        authentifier(fixture.email());
        assertThat(mouvementStockService.rechercherParCleIdempotence(
                "absente-" + UUID.randomUUID())).isEmpty();
        assertThat(mouvementStockService.rechercherParCleIdempotence(cle))
                .contains(mouvement);
    }

    @Test
    void autoriseUnAdministrateurGlobalARechercherUnMouvementDansUneAgenceInactive() {
        Fixture fixture = creerFixture(10);
        authentifier(fixture.email());
        String cle = "recherche-admin-inactif-" + UUID.randomUUID();
        MouvementStock mouvement = mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colisId(), 1, null,
                fixture.emplacementUnId(), null, null, cle);
        entityManager.find(Agence.class, fixture.agenceId()).setStatut("INACTIVE");
        Utilisateur administrateur = creerUtilisateurAvecRole("ADMINISTRATEUR", null);
        authentifier(administrateur.getEmail());

        assertThat(mouvementStockService.rechercherParCleIdempotence(cle))
                .contains(mouvement);
    }

    @Test
    void exigeLePerimetreAvantDeRejouerUnMouvementExistant() {
        Fixture fixture = creerFixture(10);
        authentifier(fixture.email());
        String cle = "rejeu-perimetre-" + UUID.randomUUID();
        MouvementStock mouvement = mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colisId(), 1, null,
                fixture.emplacementUnId(), null, null, cle);
        Utilisateur autreAgent = creerUtilisateurAvecRole(
                "AGENT_STOCK", entityManager.find(Agence.class, fixture.autreAgenceId()));
        authentifier(autreAgent.getEmail());

        assertThatThrownBy(() -> mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colisId(), 1, null,
                fixture.emplacementUnId(), null, null, cle))
                .isInstanceOf(AccessDeniedException.class);

        authentifier(fixture.email());
        assertThat(mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colisId(), 1, null,
                fixture.emplacementUnId(), null, null, cle).getId())
                .isEqualTo(mouvement.getId());
        assertThat(mouvementStockRepository.findByColis_IdOrderByDateMouvementAscIdAsc(
                fixture.colisId())).hasSize(1);
    }

    @Test
    void autoriseLeRejeuConsultatifDansUneAgenceDesormaisInactive() {
        Fixture fixture = creerFixture(10);
        authentifier(fixture.email());
        String cle = "rejeu-inactif-" + UUID.randomUUID();
        MouvementStock mouvement = mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colisId(), 1, null,
                fixture.emplacementUnId(), null, null, cle);
        entityManager.find(Agence.class, fixture.agenceId()).setStatut("INACTIVE");

        assertThat(mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colisId(), 1, null,
                fixture.emplacementUnId(), null, null, cle).getId())
                .isEqualTo(mouvement.getId());
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void annuleLinsertionSiLaSauvegardeEchoueApresPersistance() {
        TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
        Fixture fixture = transactionTemplate.execute(status -> creerFixture(10));
        authentifier(fixture.email());
        String cle = "rollback-" + UUID.randomUUID();

        doAnswer(invocation -> {
            MouvementStock mouvement = invocation.getArgument(0);
            entityManager.persist(mouvement);
            entityManager.flush();
            throw new IllegalStateException("Échec volontaire de l'insertion.");
        }).when(mouvementStockRepositorySpy).save(any(MouvementStock.class));

        assertThatThrownBy(() -> mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colisId(), 2, null,
                fixture.emplacementUnId(), null, null, cle))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Échec volontaire");

        Long mouvements = transactionTemplate.execute(status -> entityManager.createQuery(
                        "select count(m) from MouvementStock m where m.cleIdempotence = :cle",
                        Long.class)
                .setParameter("cle", cle)
                .getSingleResult());
        assertThat(mouvements).isZero();
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void serializeLesSortiesConcurrentesSurLeMemeSoldeDansH2() throws Exception {
        TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
        Fixture fixture = transactionTemplate.execute(status -> creerFixture(10));
        authentifier(fixture.email());
        mouvementStockService.creer(TypeMouvement.ENTREE, fixture.colisId(), 5,
                null, fixture.emplacementUnId(), null, null, "initial-" + UUID.randomUUID());

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch prets = new CountDownLatch(2);
        CountDownLatch depart = new CountDownLatch(1);
        try {
            List<Future<Boolean>> resultats = List.of(
                    executor.submit(() -> tenterSortie(fixture, prets, depart)),
                    executor.submit(() -> tenterSortie(fixture, prets, depart)));
            assertThat(prets.await(5, TimeUnit.SECONDS)).isTrue();
            depart.countDown();
            long reussites = resultats.stream()
                    .filter(resultat -> {
                        try {
                            return resultat.get(10, TimeUnit.SECONDS);
                        } catch (Exception exception) {
                            throw new AssertionError(exception);
                        }
                    })
                    .count();

            assertThat(reussites).isEqualTo(1);
            assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                    fixture.colisId(), fixture.emplacementUnId())).isEqualTo(1L);
        } finally {
            depart.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void retourneLeMouvementExistantApresViolationUniqueEtRollback() {
        TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
        Fixture fixture = transactionTemplate.execute(status -> creerFixture(10));
        authentifier(fixture.email());
        String cle = "recuperation-" + UUID.randomUUID();
        MouvementStock gagnantEnBase = enregistrerMouvement(
                transactionTemplate, fixture, 2, cle);

        AtomicInteger recherches = new AtomicInteger();
        doAnswer(invocation -> {
            if (recherches.getAndIncrement() < 2) {
                return Optional.empty();
            }
            return chercherMouvementParCleEnBase(cle);
        }).when(mouvementStockRepositorySpy).findByCleIdempotence(cle);

        MouvementStock gagnant = mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colisId(), 2, null,
                fixture.emplacementUnId(), null, null, cle);

        assertThat(gagnant.getId()).isEqualTo(gagnantEnBase.getId());
        assertThat(recherches.get()).isEqualTo(3);
        assertThat(nombreMouvements(transactionTemplate, cle)).isEqualTo(1L);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void deuxCreationsConcurrentesIdentiquesRetournentLeMemeMouvement() throws Exception {
        TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
        Fixture fixture = transactionTemplate.execute(status -> creerFixture(10));
        String cle = "meme-contenu-" + UUID.randomUUID();
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch prets = new CountDownLatch(2);
        CountDownLatch depart = new CountDownLatch(1);
        try {
            Future<Long> premier = executor.submit(
                    () -> tenterEntreeIdempotente(fixture, cle, prets, depart));
            Future<Long> second = executor.submit(
                    () -> tenterEntreeIdempotente(fixture, cle, prets, depart));
            assertThat(prets.await(5, TimeUnit.SECONDS)).isTrue();
            depart.countDown();

            assertThat(premier.get(15, TimeUnit.SECONDS))
                    .isEqualTo(second.get(15, TimeUnit.SECONDS));
            assertThat(nombreMouvements(transactionTemplate, cle)).isEqualTo(1L);
        } finally {
            depart.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void deuxCreationsConcurrentesAvecContenusDifferentsNeDupliquentPasLaCle()
            throws Exception {
        TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
        Fixture premierFixture = transactionTemplate.execute(status -> creerFixture(10));
        Fixture secondFixture = transactionTemplate.execute(status -> creerFixture(10));
        String cle = "contenus-differents-" + UUID.randomUUID();
        CyclicBarrier premieresLectures = new CyclicBarrier(2);
        CyclicBarrier secondesLectures = new CyclicBarrier(2);
        AtomicInteger recherches = new AtomicInteger();
        doAnswer(invocation -> {
            Optional<MouvementStock> resultat = chercherMouvementParCleEnBase(cle);
            if (cle.equals(invocation.getArgument(0))) {
                int numero = recherches.incrementAndGet();
                if (numero <= 2) {
                    premieresLectures.await(10, TimeUnit.SECONDS);
                } else if (numero <= 4) {
                    secondesLectures.await(10, TimeUnit.SECONDS);
                }
            }
            return resultat;
        }).when(mouvementStockRepositorySpy).findByCleIdempotence(cle);

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch depart = new CountDownLatch(1);
        try {
            Future<ResultatEntreeConcurrente> premier = executor.submit(() ->
                    tenterEntreeAvecContenu(
                            premierFixture, cle, depart));
            Future<ResultatEntreeConcurrente> second = executor.submit(() ->
                    tenterEntreeAvecContenu(
                            secondFixture, cle, depart));
            depart.countDown();

            assertThat(List.of(
                    premier.get(20, TimeUnit.SECONDS),
                    second.get(20, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(
                            ResultatEntreeConcurrente.CREEE,
                            ResultatEntreeConcurrente.ACCES_REFUSE);
            assertThat(nombreMouvements(transactionTemplate, cle)).isEqualTo(1L);
        } finally {
            depart.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void uneErreurDIntegriteAutreQuUneViolationUniqueNestPasRecuperee() {
        TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
        Fixture fixture = transactionTemplate.execute(status -> creerFixture(10));
        authentifier(fixture.email());
        String cle = "erreur-integrite-" + UUID.randomUUID();
        MouvementStock mouvementExistant = enregistrerMouvement(
                transactionTemplate, fixture, 2, cle);
        AtomicInteger recherches = new AtomicInteger();
        doAnswer(invocation -> {
            if (recherches.getAndIncrement() < 2) {
                return Optional.empty();
            }
            return Optional.of(mouvementExistant);
        }).when(mouvementStockRepositorySpy).findByCleIdempotence(cle);
        doThrow(new DataIntegrityViolationException(
                "Violation de clé étrangère simulée.",
                new SQLException("Violation de clé étrangère.", "23503", 23503)))
                .when(mouvementStockRepositorySpy).save(any(MouvementStock.class));

        assertThatThrownBy(() -> mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colisId(), 2, null,
                fixture.emplacementUnId(), null, null, cle))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(recherches.get()).isEqualTo(2);
        assertThat(nombreMouvements(transactionTemplate, cle)).isEqualTo(1L);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void leRollbackDeLaTransactionExterneAnnuleLeMouvement() {
        TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
        Fixture fixture = transactionTemplate.execute(status -> creerFixture(10));
        String cle = "rollback-externe-" + UUID.randomUUID();
        authentifier(fixture.email());

        assertThatThrownBy(() -> transactionTemplate.execute(status -> {
            mouvementStockService.creer(
                    TypeMouvement.ENTREE, fixture.colisId(), 2, null,
                    fixture.emplacementUnId(), null, null, cle);
            throw new IllegalStateException("Échec du cas métier appelant.");
        })).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("cas métier appelant");

        assertThat(nombreMouvements(transactionTemplate, cle)).isZero();
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void uneCollisionDansUneTransactionExterneRemonteSansRecuperation()
            throws Exception {
        TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
        Fixture premierFixture = transactionTemplate.execute(status -> creerFixture(10));
        Fixture secondFixture = transactionTemplate.execute(status -> creerFixture(10));
        String cle = "collision-externe-" + UUID.randomUUID();
        CyclicBarrier premieresLectures = new CyclicBarrier(2);
        CyclicBarrier secondesLectures = new CyclicBarrier(2);
        AtomicInteger recherches = new AtomicInteger();
        doAnswer(invocation -> {
            Optional<MouvementStock> resultat = chercherMouvementParCleEnBase(cle);
            if (cle.equals(invocation.getArgument(0))) {
                int numero = recherches.incrementAndGet();
                if (numero <= 2) {
                    premieresLectures.await(10, TimeUnit.SECONDS);
                } else if (numero <= 4) {
                    secondesLectures.await(10, TimeUnit.SECONDS);
                }
            }
            return resultat;
        }).when(mouvementStockRepositorySpy).findByCleIdempotence(cle);

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch depart = new CountDownLatch(1);
        try {
            Future<RuntimeException> premier = executor.submit(() ->
                    tenterEntreeDansTransactionExterne(
                            premierFixture, cle, depart));
            Future<RuntimeException> second = executor.submit(() ->
                    tenterEntreeDansTransactionExterne(
                            secondFixture, cle, depart));
            depart.countDown();

            RuntimeException premierErreur = premier.get(20, TimeUnit.SECONDS);
            RuntimeException secondeErreur = second.get(20, TimeUnit.SECONDS);
            assertThat((premierErreur == null) ^ (secondeErreur == null)).isTrue();
            RuntimeException erreur = premierErreur == null
                    ? secondeErreur : premierErreur;
            assertThat(erreur).isNotInstanceOf(IllegalArgumentException.class);
            assertThat(nombreMouvements(transactionTemplate, cle)).isEqualTo(1L);
        } finally {
            depart.countDown();
            executor.shutdownNow();
        }
    }

    private boolean tenterSortie(
            Fixture fixture, CountDownLatch prets, CountDownLatch depart)
            throws InterruptedException {
        authentifier(fixture.email());
        prets.countDown();
        try {
            if (!depart.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Synchronisation de test expirée.");
            }
            mouvementStockService.creer(TypeMouvement.SORTIE, fixture.colisId(), 4,
                    fixture.emplacementUnId(), null, null, null,
                    "sortie-concurrente-" + UUID.randomUUID());
            return true;
        } catch (IllegalArgumentException attendu) {
            return false;
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private Long tenterEntreeIdempotente(
            Fixture fixture, String cle, CountDownLatch prets, CountDownLatch depart)
            throws InterruptedException {
        authentifier(fixture.email());
        prets.countDown();
        try {
            if (!depart.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Synchronisation de test expirée.");
            }
            return mouvementStockService.creer(
                    TypeMouvement.ENTREE, fixture.colisId(), 2, null,
                    fixture.emplacementUnId(), null, null, cle).getId();
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private ResultatEntreeConcurrente tenterEntreeAvecContenu(
            Fixture fixture, String cle, CountDownLatch depart) throws Exception {
        authentifier(fixture.email());
        try {
            if (!depart.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Synchronisation de test expirée.");
            }
            mouvementStockService.creer(
                    TypeMouvement.ENTREE, fixture.colisId(), 2, null,
                    fixture.emplacementUnId(), null, null, cle);
            return ResultatEntreeConcurrente.CREEE;
        } catch (AccessDeniedException refusPerimetre) {
            return ResultatEntreeConcurrente.ACCES_REFUSE;
        } catch (IllegalArgumentException conflit) {
            return ResultatEntreeConcurrente.CONFLIT_METIER;
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private RuntimeException tenterEntreeDansTransactionExterne(
            Fixture fixture, String cle, CountDownLatch depart) throws Exception {
        authentifier(fixture.email());
        try {
            if (!depart.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Synchronisation de test expirée.");
            }
            TransactionTemplate transactionTemplate =
                    new TransactionTemplate(transactionManager);
            transactionTemplate.execute(status -> mouvementStockService.creer(
                    TypeMouvement.ENTREE, fixture.colisId(), 2, null,
                    fixture.emplacementUnId(), null, null, cle));
            return null;
        } catch (RuntimeException exception) {
            return exception;
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private MouvementStock creer(
            TypeMouvement type,
            Fixture fixture,
            Integer quantite,
            Long departId,
            Long arriveeId,
            String cle) {
        return mouvementStockService.creer(type, fixture.colisId(), quantite,
                departId, arriveeId, null, null, cle);
    }

    private MouvementStock enregistrerMouvement(
            TransactionTemplate transactionTemplate,
            Fixture fixture,
            int quantite,
            String cle) {
        return transactionTemplate.execute(status -> {
            Colis colis = entityManager.find(Colis.class, fixture.colisId());
            Utilisateur acteur = entityManager.find(
                    Utilisateur.class, fixture.utilisateurId());
            Emplacement destination = entityManager.find(
                    Emplacement.class, fixture.emplacementUnId());
            MouvementStock mouvement = new MouvementStock(
                    quantite, TypeMouvement.ENTREE, null, colis, acteur,
                    null, destination, null, null, cle, LocalDateTime.now());
            entityManager.persist(mouvement);
            entityManager.flush();
            return mouvement;
        });
    }

    private Long nombreMouvements(TransactionTemplate transactionTemplate, String cle) {
        return transactionTemplate.execute(status -> entityManager.createQuery(
                        "select count(m) from MouvementStock m where m.cleIdempotence = :cle",
                        Long.class)
                .setParameter("cle", cle)
                .getSingleResult());
    }

    private Optional<MouvementStock> chercherMouvementParCleEnBase(String cle) {
        return entityManager.createQuery(
                        "select m from MouvementStock m where m.cleIdempotence = :cle",
                        MouvementStock.class)
                .setParameter("cle", cle)
                .getResultList()
                .stream()
                .findFirst();
    }

    private Fixture creerFixture(Integer quantiteColis) {
        String suffix = UUID.randomUUID().toString();
        Lieu lieuUn = new Lieu("Lieu-" + suffix, "VILLE", null);
        Lieu lieuDeux = new Lieu("LieuDeux-" + suffix, "VILLE", null);
        entityManager.persist(lieuUn);
        entityManager.persist(lieuDeux);
        Agence agence = new Agence(
                "Agence-" + suffix, "Adresse", "0993000001", "ACTIVE", lieuUn);
        Agence autreAgence = new Agence(
                "Autre-" + suffix, "Adresse", "0993000002", "ACTIVE", lieuDeux);
        entityManager.persist(agence);
        entityManager.persist(autreAgence);

        Utilisateur utilisateur = new Utilisateur(
                "Nom", "Postnom", "Prenom", "0993000003",
                suffix + "@example.test", "hash-test", "ACTIF", LocalDateTime.now());
        entityManager.persist(utilisateur);
        ajouterAffectation(utilisateur, "AGENT_STOCK", agence);
        ajouterAffectation(utilisateur, "AGENT_STOCK", autreAgence);
        Contact contact = new Contact(
                "Contact", "Test", "0993000004", "Adresse", lieuUn);
        entityManager.persist(contact);
        TypeColis typeColis = new TypeColis("Type-" + suffix, null, "ACTIVE", null);
        entityManager.persist(typeColis);
        Expedition expedition = new Expedition(
                BigDecimal.ZERO, null, contact, agence, utilisateur, LocalDateTime.now());
        entityManager.persist(expedition);
        Colis colis = new Colis(
                "COLIS-" + suffix, "Carton", quantiteColis, null, "ENREGISTRE",
                LocalDateTime.now(), null, typeColis, expedition, lieuUn, contact, null);
        entityManager.persist(colis);
        entityManager.flush();

        authentifier(utilisateur.getEmail());
        Emplacement emplacementUn = emplacementService.creer(
                agence.getId(), "STOCK-1", "Emplacement un", null);
        Emplacement emplacementDeux = emplacementService.creer(
                agence.getId(), "STOCK-2", "Emplacement deux", null);
        Emplacement emplacementAutreAgence = emplacementService.creer(
                autreAgence.getId(), "STOCK-1", "Autre agence", null);
        entityManager.flush();
        return new Fixture(agence.getId(), autreAgence.getId(),
                utilisateur.getId(), utilisateur.getEmail(), colis.getId(),
                emplacementUn.getId(), emplacementDeux.getId(),
                emplacementAutreAgence.getId());
    }

    private Emplacement creerEmplacementHorsPerimetre(Fixture fixture) {
        String suffix = UUID.randomUUID().toString();
        Lieu lieu = new Lieu("Lieu-hors-perimetre-" + suffix, "VILLE", null);
        entityManager.persist(lieu);
        Agence agence = new Agence(
                "Agence-hors-perimetre-" + suffix,
                "Adresse", telephoneTest(), "ACTIVE", lieu);
        entityManager.persist(agence);
        Utilisateur administrateur = creerUtilisateurAvecRole("ADMINISTRATEUR", null);
        entityManager.flush();

        authentifier(administrateur.getEmail());
        Emplacement emplacement = emplacementService.creer(
                agence.getId(), "HORS-" + suffix.substring(0, 8), "Hors périmètre", null);
        authentifier(fixture.email());
        return emplacement;
    }

    private Utilisateur creerUtilisateurAvecRole(String codeRole, Agence agence) {
        String suffix = UUID.randomUUID().toString();
        Utilisateur utilisateur = new Utilisateur(
                "Nom", "Postnom", "Prenom", telephoneTest(),
                suffix + "@example.test", "hash-test", "ACTIF", LocalDateTime.now());
        entityManager.persist(utilisateur);
        ajouterAffectation(utilisateur, codeRole, agence);
        entityManager.flush();
        return utilisateur;
    }

    private void ajouterAffectation(
            Utilisateur utilisateur, String codeRole, Agence agence) {
        Role role = roleRepository.findByCode(codeRole).orElseGet(() -> {
            Role nouveauRole = new Role(codeRole, codeRole, null);
            entityManager.persist(nouveauRole);
            return nouveauRole;
        });
        entityManager.persist(new Affectation(
                LocalDateTime.of(2020, 1, 1, 0, 0),
                null,
                "ACTIF",
                utilisateur,
                role,
                agence));
    }

    private String telephoneTest() {
        return "099" + String.format(
                "%07d", Math.floorMod(UUID.randomUUID().hashCode(), 10_000_000));
    }

    private Colis creerColisLie(
            Fixture fixture, String reference, Integer quantite, Colis parent) {
        Colis colisBase = entityManager.find(Colis.class, fixture.colisId());
        Colis colis = new Colis(
                reference, "Carton", quantite, null, "ENREGISTRE", LocalDateTime.now(),
                null, colisBase.getTypeColis(), colisBase.getExpedition(),
                colisBase.getDestination(), colisBase.getDestinataire(), parent);
        entityManager.persist(colis);
        return colis;
    }

    private OperationColis creerOperationPourColis(Fixture fixture, Colis colis) {
        return creerOperationPourColis(
                fixture,
                colis,
                TypeOperation.EMBARQUEMENT,
                1,
                entityManager.find(Utilisateur.class, fixture.utilisateurId()));
    }

    private OperationColis creerOperationPourColis(
            Fixture fixture,
            Colis colis,
            TypeOperation typeOperation,
            int quantite,
            Utilisateur utilisateur) {
        String suffix = UUID.randomUUID().toString();
        Bus bus = new Bus("BUS-" + suffix.substring(0, 8), "Marque", "Modele", 20, "ACTIF");
        entityManager.persist(bus);
        Itineraire itineraire = new Itineraire("Itineraire-" + suffix, null, "ACTIF");
        entityManager.persist(itineraire);
        Agence agence = entityManager.find(Agence.class, fixture.agenceId());
        Lieu lieu = colis.getDestination();
        Transport transport = new Transport(
                "TRANSPORT-" + suffix, null, null, null, null, "EN_COURS",
                null, bus, itineraire, agence, agence);
        entityManager.persist(transport);
        TransportArret arret = new TransportArret(
                transport, lieu, 1, TypeArret.INTERMEDIAIRE, null, null, null);
        entityManager.persist(arret);
        arret.enregistrerPassage(1, LocalDateTime.now());
        ColisTransport participation = new ColisTransport(
                colis, transport, arret, quantite, null);
        entityManager.persist(participation);
        OperationColis operation = new OperationColis(
                typeOperation, quantite, null, participation, utilisateur,
                agence, arret, false, suffix, LocalDateTime.now());
        entityManager.persist(operation);
        entityManager.flush();
        return operation;
    }

    private long nombreAudits() {
        return entityManager.createQuery(
                "select count(j) from JournalAudit j", Long.class).getSingleResult();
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
            Long colisId,
            Long emplacementUnId,
            Long emplacementDeuxId,
            Long emplacementAutreAgenceId) {
    }

    private enum ResultatEntreeConcurrente {
        CREEE,
        ACCES_REFUSE,
        CONFLIT_METIER
    }
}
