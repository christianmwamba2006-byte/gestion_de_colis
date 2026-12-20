package com.ngokaf.service;

import com.ngokaf.entity.*;
import com.ngokaf.repository.MouvementStockRepository;
import com.ngokaf.repository.RemiseColisRepository;
import com.ngokaf.repository.RoleRepository;
import com.ngokaf.security.CodeRetraitHmac;
import jakarta.persistence.EntityManager;
import jakarta.persistence.FlushModeType;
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
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.Optional;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "NGOKAF_HMAC_SECRET=test-secret-with-at-least-32-characters")
@Transactional
class RemiseColisServiceTest {

    private static final String CODE_RETRAIT = "code-test-4821";

    @PersistenceContext
    private EntityManager entityManager;

    @Autowired
    private RemiseColisService remiseColisService;

    @Autowired
    private MouvementStockService mouvementStockService;

    @Autowired
    private MouvementStockRepository mouvementStockRepository;

    @Autowired
    private EmplacementService emplacementService;

    @Autowired
    private OperationColisService operationColisService;

    @Autowired
    private RoleRepository roleRepository;

    @Autowired
    private CodeRetraitHmac codeRetraitHmac;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @SpyBean
    private MouvementStockService mouvementStockServiceSpy;

    @SpyBean
    private RemiseColisRepository remiseColisRepositorySpy;

    @AfterEach
    void nettoyerContexteAuthentification() {
        SecurityContextHolder.clearContext();
        reset(mouvementStockServiceSpy);
        reset(remiseColisRepositorySpy);
    }

    @Test
    void remetUnColisDePlusieursEmplacementsAvecDesSortiesExactes() {
        Fixture fixture = creerFixture(10);
        authentifier(fixture.email());
        ajouterStock(fixture, fixture.emplacementUnId(), 2);
        ajouterStock(fixture, fixture.emplacementDeuxId(), 3);

        CreerRemiseRequest demande = demande(
                fixture, 4, "multi-" + UUID.randomUUID(),
                allocation(fixture.emplacementUnId(), 2),
                allocation(fixture.emplacementDeuxId(), 2));
        ResultatRemise resultat = remiseColisService.remettre(demande, CODE_RETRAIT);
        List<Long> identifiantsSortiesAvantRejeu =
                mouvementStockRepository.findByRemise_IdOrderByDateMouvementAscIdAsc(
                                resultat.remise().getId()).stream()
                        .map(MouvementStock::getId)
                        .toList();
        long soldeUnAvantRejeu = mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colisId(), fixture.emplacementUnId());
        long soldeDeuxAvantRejeu = mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colisId(), fixture.emplacementDeuxId());

        ResultatRemise rejeu = remiseColisService.remettre(demande, CODE_RETRAIT);
        entityManager.flush();
        entityManager.clear();

        RemiseColis remise = entityManager.find(RemiseColis.class, resultat.remise().getId());
        List<MouvementStock> sorties =
                mouvementStockRepository.findByRemise_IdOrderByDateMouvementAscIdAsc(
                        remise.getId());
        assertThat(resultat.estReussie()).isTrue();
        assertThat(rejeu.remise().getId()).isEqualTo(remise.getId());
        assertThat(nombreRemises(fixture.colisId())).isEqualTo(1);
        assertThat(remise.getEmplacement()).isNull();
        assertThat(sorties).hasSize(2)
                .allSatisfy(sortie -> {
                    assertThat(sortie.getTypeMouvement()).isEqualTo(TypeMouvement.SORTIE);
                    assertThat(sortie.getRemise().getId()).isEqualTo(remise.getId());
                    assertThat(sortie.getColis().getId()).isEqualTo(fixture.colisId());
                });
        assertThat(sorties).extracting(MouvementStock::getId)
                .containsExactlyElementsOf(identifiantsSortiesAvantRejeu);
        assertThat(sorties).extracting(MouvementStock::getQuantite)
                .containsExactlyInAnyOrder(2, 2);
        assertThat(soldeUnAvantRejeu).isZero();
        assertThat(soldeDeuxAvantRejeu).isEqualTo(1L);
        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colisId(), fixture.emplacementUnId())).isEqualTo(soldeUnAvantRejeu);
        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colisId(), fixture.emplacementDeuxId())).isEqualTo(soldeDeuxAvantRejeu);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void refuseUneRemiseDepuisUneAgenceInactiveEtAnnuleLaRemiseEtSesMouvements() {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        Fixture fixture = transaction.execute(status -> creerFixture(10));
        authentifier(fixture.email());
        transaction.execute(status -> {
            ajouterStock(fixture, fixture.emplacementUnId(), 3);
            entityManager.find(Emplacement.class, fixture.emplacementUnId())
                    .getAgence().setStatut("INACTIVE");
            return null;
        });

        assertThatThrownBy(() -> remiseColisService.remettre(
                demande(fixture, 1, "remise-agence-inactive-" + UUID.randomUUID(),
                        allocation(fixture.emplacementUnId(), 1)),
                CODE_RETRAIT))
                .isInstanceOf(AccessDeniedException.class);

        Long remisesApresRefus = transaction.execute(
                status -> nombreRemises(fixture.colisId()));
        Long mouvementsDeRemiseApresRefus = transaction.execute(
                status -> nombreMouvementsLieesAUneRemise(fixture.colisId()));
        Integer mouvementsDuColisApresRefus = transaction.execute(
                status -> mouvementStockRepository
                        .findByColis_IdOrderByDateMouvementAscIdAsc(
                                fixture.colisId()).size());
        Long soldeApresRefus = transaction.execute(
                status -> mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                        fixture.colisId(), fixture.emplacementUnId()));

        assertThat(remisesApresRefus).isZero();
        assertThat(mouvementsDeRemiseApresRefus).isZero();
        assertThat(mouvementsDuColisApresRefus).isEqualTo(1);
        assertThat(soldeApresRefus).isEqualTo(3L);
    }

    @Test
    void refuseUnRoleIncorrectSansCreerDeRemiseNiDeTentative() {
        Fixture fixture = creerFixture(5);
        authentifier(fixture.email());
        affectation(fixture).setRole(obtenirRole("AGENT_ENREGISTREMENT"));

        assertThatThrownBy(() -> remiseColisService.remettre(
                demande(fixture, 1, "role-refuse-" + UUID.randomUUID()), CODE_RETRAIT))
                .isInstanceOf(AccessDeniedException.class);
        verifierAucuneMutation(fixture);
    }

    @Test
    void refuseUneAffectationDansUneAutreAgenceSansMutation() {
        Fixture fixture = creerFixture(5);
        authentifier(fixture.email());
        affectation(fixture).setAgence(creerAgence("autre-agence"));

        assertThatThrownBy(() -> remiseColisService.remettre(
                demande(fixture, 1, "mauvaise-agence-" + UUID.randomUUID()), CODE_RETRAIT))
                .isInstanceOf(AccessDeniedException.class);
        verifierAucuneMutation(fixture);
    }

    @Test
    void refuseUneAffectationInactiveOuHorsDeSaPeriodeDeValidite() {
        Fixture fixture = creerFixture(5);
        authentifier(fixture.email());
        Affectation affectation = affectation(fixture);

        affectation.setStatut("INACTIF");
        refuserRemiseSansMutation(fixture, "affectation-inactive");

        affectation.setStatut("ACTIF");
        affectation.setDateDebut(LocalDateTime.now().plusDays(1));
        refuserRemiseSansMutation(fixture, "affectation-future");

        affectation.setDateDebut(LocalDateTime.of(2020, 1, 1, 0, 0));
        affectation.setDateFin(LocalDateTime.now().minus(1, ChronoUnit.DAYS));
        refuserRemiseSansMutation(fixture, "affectation-expiree");
    }

    @Test
    void refuseUneRemiseDirecteDepuisUneAgenceInactiveSansMutation() {
        Fixture fixture = creerFixture(5);
        authentifier(fixture.email());
        entityManager.find(Agence.class, fixture.agenceId()).setStatut("INACTIVE");

        assertThatThrownBy(() -> remiseColisService.remettre(
                demande(fixture, 1, "direct-agence-inactive-" + UUID.randomUUID()),
                CODE_RETRAIT))
                .isInstanceOf(AccessDeniedException.class);
        verifierAucuneMutation(fixture);
    }

    @Test
    void refuseUneRemiseDirecteLorsqueLagenceOrigineEstAbsente() {
        Fixture fixture = creerFixture(5);
        authentifier(fixture.email());
        FlushModeType modeInitial = entityManager.getFlushMode();
        entityManager.setFlushMode(FlushModeType.COMMIT);
        try {
            entityManager.find(Colis.class, fixture.colisId())
                    .getExpedition().setAgenceOrigine(null);

            assertThatThrownBy(() -> remiseColisService.remettre(
                    demande(fixture, 1, "agence-origine-absente-" + UUID.randomUUID()),
                    CODE_RETRAIT))
                    .isInstanceOf(AccessDeniedException.class);
            assertThat(nombreRemises(fixture.colisId())).isZero();
            assertThat(nombreTentatives(fixture.colisId())).isZero();
        } finally {
            entityManager.setFlushMode(modeInitial);
        }
    }

    @Test
    void autoriseUnAdministrateurGlobalEtRefuseUnAdministrateurNonGlobal() {
        Fixture global = creerFixture(5);
        authentifier(global.email());
        Affectation globalAffectation = affectation(global);
        globalAffectation.setRole(obtenirRole("ADMINISTRATEUR"));
        globalAffectation.setAgence(null);
        ajouterStock(global, global.emplacementUnId(), 1);

        ResultatRemise remise = remiseColisService.remettre(
                demande(global, 1, "admin-global-" + UUID.randomUUID(),
                        allocation(global.emplacementUnId(), 1)),
                CODE_RETRAIT);
        assertThat(remise.estReussie()).isTrue();
        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                global.colisId(), global.emplacementUnId())).isZero();

        Fixture local = creerFixture(5);
        authentifier(local.email());
        Affectation locale = affectation(local);
        locale.setRole(obtenirRole("ADMINISTRATEUR"));

        assertThatThrownBy(() -> remiseColisService.remettre(
                demande(local, 1, "admin-local-" + UUID.randomUUID()), CODE_RETRAIT))
                .isInstanceOf(AccessDeniedException.class);
        verifierAucuneMutation(local);
    }

    @Test
    void apresTransportAutoriseUniquementDansLAgenceDuDernierDechargement() {
        Fixture fixture = creerFixture(5);
        authentifier(fixture.email());
        Agence agenceReception = creerAgence("agence-reception");
        Emplacement emplacementReception = creerEmplacement(agenceReception, "reception");
        enregistrerDechargementReel(
                fixture,
                entityManager.find(Agence.class, fixture.agenceId()),
                agenceReception,
                null,
                emplacementReception.getId());
        affectation(fixture).setAgence(
                entityManager.find(Agence.class, fixture.agenceId()));

        assertThatThrownBy(() -> remiseColisService.remettre(
                demande(fixture, 1, "dechargement-mauvaise-agence-" + UUID.randomUUID()),
                CODE_RETRAIT))
                .isInstanceOf(AccessDeniedException.class);
        affectation(fixture).setAgence(agenceReception);
        assertThatThrownBy(() -> remiseColisService.remettre(
                demande(fixture, 1, "dechargement-allocation-incoherente-" + UUID.randomUUID(),
                        allocation(fixture.emplacementUnId(), 1)),
                CODE_RETRAIT))
                .isInstanceOf(AccessDeniedException.class);
        verifierAucuneMutation(fixture);

        affectation(fixture).setAgence(agenceReception);
        ResultatRemise resultat = remiseColisService.remettre(
                demande(fixture, 1, "dechargement-bonne-agence-" + UUID.randomUUID(),
                        allocation(emplacementReception.getId(), 1)),
                CODE_RETRAIT);

        assertThat(resultat.estReussie()).isTrue();
        assertThat(nombreRemises(fixture.colisId())).isEqualTo(1);
        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colisId(), emplacementReception.getId())).isZero();
        assertThat(mouvementStockRepository.findByRemise_IdOrderByDateMouvementAscIdAsc(
                resultat.remise().getId())).hasSize(1);
    }

    @Test
    void dechargementReelExigeUneAllocationEtLaRemiseSortLeStock() {
        Fixture fixture = creerFixture(5);
        authentifier(fixture.email());
        Agence agenceReception = entityManager.find(Agence.class, fixture.agenceId());
        enregistrerDechargementReel(
                fixture,
                agenceReception,
                agenceReception,
                null,
                fixture.emplacementUnId());
        affectation(fixture).setAgence(agenceReception);

        assertThatThrownBy(() -> remiseColisService.remettre(
                demande(fixture, 1, "dechargement-sans-allocation-" + UUID.randomUUID()),
                CODE_RETRAIT))
                .isInstanceOf(AccessDeniedException.class);
        verifierAucuneMutation(fixture);
        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colisId(), fixture.emplacementUnId())).isEqualTo(1L);
    }

    @Test
    void dechargementReelAvecAllocationValideDiminueLeStock() {
        Fixture fixture = creerFixture(5);
        authentifier(fixture.email());
        Agence agence = entityManager.find(Agence.class, fixture.agenceId());
        enregistrerDechargementReel(
                fixture, agence, agence, null, fixture.emplacementUnId());
        affectation(fixture).setAgence(agence);

        ResultatRemise resultat = remiseColisService.remettre(
                demande(fixture, 1, "dechargement-allocation-" + UUID.randomUUID(),
                        allocation(fixture.emplacementUnId(), 1)),
                CODE_RETRAIT);

        assertThat(resultat.estReussie()).isTrue();
        assertThat(nombreRemises(fixture.colisId())).isEqualTo(1);
        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colisId(), fixture.emplacementUnId())).isZero();
        assertThat(mouvementStockRepository.findByRemise_IdOrderByDateMouvementAscIdAsc(
                resultat.remise().getId())).singleElement()
                .satisfies(mouvement -> {
                    assertThat(mouvement.getTypeMouvement()).isEqualTo(TypeMouvement.SORTIE);
                    assertThat(mouvement.getQuantite()).isEqualTo(1);
                });
    }

    @Test
    void mouvementIndependantAvecLaMemeDateQueLeDechargementExigeLesAllocations() {
        Fixture fixture = creerFixture(5);
        authentifier(fixture.email());
        Agence agenceB = creerAgence("date-egale-agence-b");
        Emplacement emplacementB = creerEmplacement(agenceB, "date-egale");
        OperationColis dechargement = enregistrerDechargementReel(
                fixture,
                entityManager.find(Agence.class, fixture.agenceId()),
                entityManager.find(Agence.class, fixture.agenceId()),
                null,
                fixture.emplacementUnId());

        transfererStock(fixture, entityManager.find(Agence.class, fixture.agenceId()),
                fixture.emplacementUnId(), agenceB, emplacementB);

        LocalDateTime dateDechargement = dechargement.getDateOperation();
        entityManager.createQuery(
                        "update MouvementStock m set m.dateMouvement = :date "
                                + "where m.colis.id = :colisId")
                .setParameter("date", dateDechargement)
                .setParameter("colisId", fixture.colisId())
                .executeUpdate();
        entityManager.flush();
        entityManager.clear();

        assertThatThrownBy(() -> remiseColisService.remettre(
                demande(fixture, 1, "mouvement-date-egale-sans-allocation-"
                        + UUID.randomUUID()),
                CODE_RETRAIT))
                .isInstanceOf(AccessDeniedException.class);
        verifierAucuneMutation(fixture);

        affectation(fixture).setAgence(agenceB);
        ResultatRemise resultat = remiseColisService.remettre(
                demande(fixture, 1, "mouvement-date-egale-allocation-"
                        + UUID.randomUUID(), allocation(emplacementB.getId(), 1)),
                CODE_RETRAIT);
        assertThat(resultat.estReussie()).isTrue();
    }

    @Test
    void plusieursTransfertsEtUnNouveauDechargementRetiennentLeDernierDechargement() {
        Fixture fixture = creerFixture(5);
        authentifier(fixture.email());
        Agence agenceA = entityManager.find(Agence.class, fixture.agenceId());
        Emplacement emplacementA = entityManager.find(
                Emplacement.class, fixture.emplacementUnId());
        OperationColis premierDechargement = enregistrerDechargementReel(
                fixture, agenceA, agenceA, null, emplacementA.getId());

        Agence agenceB = creerAgence("transfert-b");
        Emplacement emplacementB = creerEmplacement(agenceB, "b");
        transfererStock(fixture, agenceA, emplacementA.getId(), agenceB, emplacementB);

        Agence agenceC = creerAgence("transfert-c");
        Emplacement emplacementC = creerEmplacement(agenceC, "c");
        transfererStock(fixture, agenceB, emplacementB.getId(), agenceC, emplacementC);
        transfererStock(fixture, agenceC, emplacementC.getId(), agenceA, emplacementA);

        assertThatThrownBy(() -> remiseColisService.remettre(
                demande(fixture, 1, "retour-agence-sans-allocation-" + UUID.randomUUID()),
                CODE_RETRAIT))
                .isInstanceOf(AccessDeniedException.class);
        verifierAucuneMutation(fixture);
        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colisId(), emplacementA.getId())).isEqualTo(1L);

        OperationColis secondDechargement = enregistrerDechargementReel(
                fixture, agenceA, agenceA, emplacementA.getId(), emplacementA.getId());
        assertThat(secondDechargement.getDateOperation())
                .isAfterOrEqualTo(premierDechargement.getDateOperation());

        affectation(fixture).setAgence(agenceA);
        ResultatRemise resultat = remiseColisService.remettre(
                demande(fixture, 1, "dernier-dechargement-apres-retours-"
                        + UUID.randomUUID(), allocation(emplacementA.getId(), 1)),
                CODE_RETRAIT);

        assertThat(resultat.estReussie()).isTrue();
        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colisId(), emplacementA.getId())).isZero();
    }

    @Test
    void exigeLesAllocationsApresUnTransfertDeStockEtAutoriseLagenceActuelle() {
        Fixture fixture = creerFixture(5);
        authentifier(fixture.email());
        Agence agenceActuelle = transfererStockApresDechargement(fixture);
        long mouvementsAvant = mouvementStockRepository
                .findByColis_IdOrderByDateMouvementAscIdAsc(fixture.colisId()).size();
        String statutAvant = entityManager.find(Colis.class, fixture.colisId()).getStatut();

        assertThatThrownBy(() -> remiseColisService.remettre(
                demande(fixture, 1, "sans-allocation-apres-transfert-" + UUID.randomUUID()),
                CODE_RETRAIT))
                .isInstanceOf(AccessDeniedException.class);
        verifierAucuneMutation(fixture);
        assertThat(entityManager.find(Colis.class, fixture.colisId()).getStatut())
                .isEqualTo(statutAvant);
        assertThat(mouvementStockRepository
                .findByColis_IdOrderByDateMouvementAscIdAsc(fixture.colisId()))
                .hasSize((int) mouvementsAvant);
        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colisId(), fixture.emplacementUnId())).isZero();

        affectation(fixture).setAgence(agenceActuelle);
        Emplacement emplacementActuel = emplacementPourAgence(agenceActuelle);
        ResultatRemise remise = remiseColisService.remettre(
                demande(fixture, 1, "allocation-agence-actuelle-" + UUID.randomUUID(),
                        allocation(emplacementActuel.getId(), 1)),
                CODE_RETRAIT);

        assertThat(remise.estReussie()).isTrue();
        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colisId(), emplacementActuel.getId())).isZero();
    }

    @Test
    void refuseLagenceDuDechargementQuandLeStockActuelEstDansUneAutreAgence() {
        Fixture fixture = creerFixture(5);
        authentifier(fixture.email());
        Agence agenceActuelle = transfererStockApresDechargement(fixture);
        Emplacement emplacementActuel = emplacementPourAgence(agenceActuelle);
        affectation(fixture).setAgence(entityManager.find(Agence.class, fixture.agenceId()));
        long mouvementsAvant = mouvementStockRepository
                .findByColis_IdOrderByDateMouvementAscIdAsc(fixture.colisId()).size();

        assertThatThrownBy(() -> remiseColisService.remettre(
                demande(fixture, 1, "agence-dechargement-refusee-" + UUID.randomUUID(),
                        allocation(emplacementActuel.getId(), 1)),
                CODE_RETRAIT))
                .isInstanceOf(AccessDeniedException.class);

        verifierAucuneMutation(fixture);
        assertThat(mouvementStockRepository
                .findByColis_IdOrderByDateMouvementAscIdAsc(fixture.colisId()))
                .hasSize((int) mouvementsAvant);
        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colisId(), emplacementActuel.getId())).isEqualTo(1L);
    }

    @Test
    void refuseUnTransportSansDechargementEnregistre() {
        Fixture fixture = creerFixture(5);
        authentifier(fixture.email());
        enregistrerParticipationTransportSansOperation(fixture);

        assertThatThrownBy(() -> remiseColisService.remettre(
                demande(fixture, 1, "sans-dechargement-" + UUID.randomUUID()), CODE_RETRAIT))
                .isInstanceOf(AccessDeniedException.class);
        verifierAucuneMutation(fixture);
    }

    @Test
    void refuseUneRemiseDeStockDontLesEmplacementsAppartiennentADesAgencesDifferentes() {
        Fixture fixture = creerFixture(5);
        authentifier(fixture.email());
        Agence autreAgence = creerAgence("agence-stock-divergente");
        Emplacement emplacementAutreAgence = new Emplacement(
                "DEPOT-" + UUID.randomUUID(), "Stock autre agence", null,
                StatutEmplacement.ACTIF, autreAgence);
        entityManager.persist(emplacementAutreAgence);
        entityManager.flush();

        assertThatThrownBy(() -> remiseColisService.remettre(
                demande(fixture, 2, "multi-agence-" + UUID.randomUUID(),
                        allocation(fixture.emplacementUnId(), 1),
                        allocation(emplacementAutreAgence.getId(), 1)),
                CODE_RETRAIT))
                .isInstanceOf(AccessDeniedException.class);
        verifierAucuneMutation(fixture);
    }

    @Test
    void refuseUneRemiseSiLagenceDeLEmplacementNestPasDeterminable() {
        Fixture fixture = creerFixture(5);
        authentifier(fixture.email());

        assertThatThrownBy(() -> remiseColisService.remettre(
                demande(fixture, 1, "emplacement-absent-" + UUID.randomUUID(),
                        allocation(Long.MAX_VALUE, 1)),
                CODE_RETRAIT))
                .isInstanceOf(AccessDeniedException.class);
        verifierAucuneMutation(fixture);
    }

    @Test
    void refuseLeRejeuApresRetraitDesDroitsDeLagence() {
        Fixture fixture = creerFixture(5);
        authentifier(fixture.email());
        String cle = "rejeu-droit-retire-" + UUID.randomUUID();
        CreerRemiseRequest demande = demande(fixture, 1, cle);
        ResultatRemise premiere = remiseColisService.remettre(demande, CODE_RETRAIT);
        affectation(fixture).setDateFin(LocalDateTime.now().minusDays(1));

        assertThatThrownBy(() -> remiseColisService.remettre(demande, CODE_RETRAIT))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(premiere.estReussie()).isTrue();
        assertThat(nombreRemises(fixture.colisId())).isEqualTo(1);
        assertThat(nombreTentatives(fixture.colisId())).isZero();
    }

    @Test
    void remetDirectementSansCreerDeMouvementStockEtCumuleLesRemises() {
        Fixture fixture = creerFixture(5);
        authentifier(fixture.email());
        String clePremiere = "direct-1-" + UUID.randomUUID();
        String cleSeconde = "direct-2-" + UUID.randomUUID();

        ResultatRemise premiere = remiseColisService.remettre(
                demande(fixture, 3, clePremiere), CODE_RETRAIT);
        ResultatRemise seconde = remiseColisService.remettre(
                demande(fixture, 2, cleSeconde), CODE_RETRAIT);

        assertThat(premiere.estReussie()).isTrue();
        assertThat(seconde.estReussie()).isTrue();
        assertThat(mouvementStockRepository.findByRemise_IdOrderByDateMouvementAscIdAsc(
                premiere.remise().getId())).isEmpty();
        assertThat(mouvementStockRepository.findByRemise_IdOrderByDateMouvementAscIdAsc(
                seconde.remise().getId())).isEmpty();

        ResultatRemise depassement = remiseColisService.remettre(
                demande(fixture, 1, "direct-3-" + UUID.randomUUID()), CODE_RETRAIT);
        assertThat(depassement.estReussie()).isFalse();
        assertThat(depassement.tentative().getResultat())
                .isEqualTo(ResultatTentativeRemise.QUANTITE_INDISPONIBLE);
        assertThat(nombreRemises(fixture.colisId())).isEqualTo(2);
    }

    @Test
    void tentativeEchoueeNeCreeAucuneSortieEtNeStockePasLeCode() {
        Fixture fixture = creerFixture(5);
        authentifier(fixture.email());
        ajouterStock(fixture, fixture.emplacementUnId(), 5);
        String verificateur = entityManager.find(Colis.class, fixture.colisId())
                .getVerificateurCodeRetrait();

        ResultatRemise resultat = remiseColisService.remettre(
                demande(fixture, 2, "code-invalide-" + UUID.randomUUID(),
                        allocation(fixture.emplacementUnId(), 2)),
                "mauvais-code");

        assertThat(resultat.estReussie()).isFalse();
        assertThat(resultat.tentative().getResultat())
                .isEqualTo(ResultatTentativeRemise.CODE_SECRET_INCORRECT);
        assertThat(resultat.tentative().getRemise()).isNull();
        assertThat(resultat.tentative().toString())
                .doesNotContain("mauvais-code", verificateur, CODE_RETRAIT);
        assertThat(nombreRemises(fixture.colisId())).isZero();
        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colisId(), fixture.emplacementUnId())).isEqualTo(5);
        assertThat(nombreMouvementsLieesAUneRemise(fixture.colisId())).isZero();
    }

    @Test
    void refuseUneSortieInsuffisanteSansPersisterDeRemiseNiDeMouvementPartiel() {
        Fixture fixture = creerFixture(5);
        authentifier(fixture.email());
        ajouterStock(fixture, fixture.emplacementUnId(), 1);

        ResultatRemise resultat = remiseColisService.remettre(
                demande(fixture, 2, "insuffisant-" + UUID.randomUUID(),
                        allocation(fixture.emplacementUnId(), 2)),
                CODE_RETRAIT);

        assertThat(resultat.estReussie()).isFalse();
        assertThat(resultat.tentative().getResultat())
                .isEqualTo(ResultatTentativeRemise.QUANTITE_INDISPONIBLE);
        assertThat(nombreRemises(fixture.colisId())).isZero();
        assertThat(nombreMouvementsLieesAUneRemise(fixture.colisId())).isZero();
        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colisId(), fixture.emplacementUnId())).isEqualTo(1);
    }

    @Test
    void refuseUneAllocationDontLaSommeNeCorrespondPasALaQuantiteRemise() {
        Fixture fixture = creerFixture(5);
        authentifier(fixture.email());
        ajouterStock(fixture, fixture.emplacementUnId(), 5);

        assertThatThrownBy(() -> remiseColisService.remettre(
                demande(fixture, 2, "somme-invalide-" + UUID.randomUUID(),
                        allocation(fixture.emplacementUnId(), 1)),
                CODE_RETRAIT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("correspondre");
        assertThat(nombreRemises(fixture.colisId())).isZero();
        assertThat(nombreMouvementsLieesAUneRemise(fixture.colisId())).isZero();
        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colisId(), fixture.emplacementUnId())).isEqualTo(5);
    }

    @Test
    void rejoueUneCleIdentiqueSansDupliquerLesSortiesEtRefuseUnContenuDifferent() {
        Fixture fixture = creerFixture(8);
        authentifier(fixture.email());
        ajouterStock(fixture, fixture.emplacementUnId(), 8);
        String cle = "rejeu-" + UUID.randomUUID();
        CreerRemiseRequest demande = demande(
                fixture, 2, cle, allocation(fixture.emplacementUnId(), 2));

        ResultatRemise premiere = remiseColisService.remettre(demande, CODE_RETRAIT);
        ResultatRemise rejeu = remiseColisService.remettre(demande, CODE_RETRAIT);

        assertThat(rejeu.remise().getId()).isEqualTo(premiere.remise().getId());
        assertThat(nombreRemises(fixture.colisId())).isEqualTo(1);
        assertThat(mouvementStockRepository.findByRemise_IdOrderByDateMouvementAscIdAsc(
                premiere.remise().getId())).hasSize(1);
        assertThatThrownBy(() -> remiseColisService.remettre(
                demande(fixture, 3, cle, allocation(fixture.emplacementUnId(), 3)),
                CODE_RETRAIT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("déjà utilisée");
        assertThat(nombreRemises(fixture.colisId())).isEqualTo(1);
        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colisId(), fixture.emplacementUnId())).isEqualTo(6);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void uneErreurApresLaSortieAnnuleRemiseEtMouvement() {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        Fixture fixture = transaction.execute(status -> creerFixture(5));
        authentifier(fixture.email());
        mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colisId(), 5, null,
                fixture.emplacementUnId(), null, null, "seed-" + UUID.randomUUID());

        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new IllegalStateException("Échec simulé après la sortie Stock.");
        }).when(mouvementStockServiceSpy).creer(
                eq(TypeMouvement.SORTIE), eq(fixture.colisId()), eq(2),
                eq(fixture.emplacementUnId()), isNull(), isNull(),
                anyLong(), anyString());

        assertThatThrownBy(() -> remiseColisService.remettre(
                demande(fixture, 2, "rollback-" + UUID.randomUUID(),
                        allocation(fixture.emplacementUnId(), 2)),
                CODE_RETRAIT))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("après la sortie");

        Long remises = transaction.execute(status -> nombreRemises(fixture.colisId()));
        Long mouvementsLies = transaction.execute(
                status -> nombreMouvementsLieesAUneRemise(fixture.colisId()));
        long solde = transaction.execute(status ->
                mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                        fixture.colisId(), fixture.emplacementUnId()));
        assertThat(remises).isZero();
        assertThat(mouvementsLies).isZero();
        assertThat(solde).isEqualTo(5);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void rejointUneTransactionExterneEtAnnuleToutSiElleEchoue() {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        Fixture fixture = transaction.execute(status -> creerFixture(5));
        authentifier(fixture.email());
        mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colisId(), 5, null,
                fixture.emplacementUnId(), null, null, "seed-" + UUID.randomUUID());

        assertThatThrownBy(() -> transaction.execute(status -> {
            remiseColisService.remettre(
                    demande(fixture, 2, "externe-" + UUID.randomUUID(),
                            allocation(fixture.emplacementUnId(), 2)),
                    CODE_RETRAIT);
            throw new IllegalStateException("Échec de la transaction appelante.");
        })).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("transaction appelante");

        Long remises = transaction.execute(status -> nombreRemises(fixture.colisId()));
        Long mouvements = transaction.execute(
                status -> nombreMouvementsLieesAUneRemise(fixture.colisId()));
        Long solde = transaction.execute(status ->
                mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                        fixture.colisId(), fixture.emplacementUnId()));
        assertThat(remises).isZero();
        assertThat(mouvements).isZero();
        assertThat(solde).isEqualTo(5);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void deuxAppelsConcurrentsAvecLaMemeCleNeCreentQuUneRemise() throws Exception {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        Fixture fixture = transaction.execute(status -> creerFixture(5));
        String cle = "concurrent-" + UUID.randomUUID();
        CountDownLatch prets = new CountDownLatch(2);
        CountDownLatch depart = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Long> premier = executor.submit(() ->
                    remettreConcurremment(fixture, cle, prets, depart));
            Future<Long> second = executor.submit(() ->
                    remettreConcurremment(fixture, cle, prets, depart));
            assertThat(prets.await(5, TimeUnit.SECONDS)).isTrue();
            depart.countDown();

            assertThat(premier.get(15, TimeUnit.SECONDS))
                    .isEqualTo(second.get(15, TimeUnit.SECONDS));
            Long remises = transaction.execute(
                    status -> nombreRemises(fixture.colisId()));
            assertThat(remises).isEqualTo(1);
        } finally {
            depart.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void deuxRemisesConcurrentesAvecDesClesDifferentesRespectentLePlafond()
            throws Exception {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        Fixture fixture = transaction.execute(status -> creerFixture(5));
        authentifier(fixture.email());
        mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colisId(), 5, null,
                fixture.emplacementUnId(), null, null, "concurrent-seed-" + UUID.randomUUID());

        CountDownLatch prets = new CountDownLatch(2);
        CountDownLatch depart = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<RemiseOutcome> premiere = executor.submit(() ->
                    tenterRemiseAvecCleDistincte(
                            fixture, 3, "plafond-a-" + UUID.randomUUID(), prets, depart));
            Future<RemiseOutcome> seconde = executor.submit(() ->
                    tenterRemiseAvecCleDistincte(
                            fixture, 3, "plafond-b-" + UUID.randomUUID(), prets, depart));
            assertThat(prets.await(5, TimeUnit.SECONDS)).isTrue();
            depart.countDown();

            List<RemiseOutcome> resultats = List.of(
                    premiere.get(20, TimeUnit.SECONDS),
                    seconde.get(20, TimeUnit.SECONDS));
            assertThat(resultats).filteredOn(RemiseOutcome::reussie).hasSize(1);
            assertThat(resultats).filteredOn(resultat -> !resultat.reussie()).hasSize(1);
            assertThat(resultats).filteredOn(resultat -> !resultat.reussie())
                    .extracting(RemiseOutcome::resultat)
                    .containsExactly(ResultatTentativeRemise.QUANTITE_INDISPONIBLE);

            Long nombreRemises = transaction.execute(
                    status -> nombreRemises(fixture.colisId()));
            List<RemiseColis> remises = transaction.execute(status ->
                    entityManager.createQuery(
                                    "select r from RemiseColis r where r.colis.id = :colisId",
                                    RemiseColis.class)
                            .setParameter("colisId", fixture.colisId())
                            .getResultList());
            assertThat(nombreRemises).isEqualTo(1);
            assertThat(remises).extracting(RemiseColis::getQuantiteRemise)
                    .containsExactly(3);
            int quantiteRemiseTotale = remises.stream()
                    .mapToInt(RemiseColis::getQuantiteRemise)
                    .sum();
            assertThat(quantiteRemiseTotale).isLessThanOrEqualTo(5);

            RemiseOutcome remiseAcceptee = resultats.stream()
                    .filter(RemiseOutcome::reussie)
                    .findFirst()
                    .orElseThrow();
            Long mouvementsLies = transaction.execute(status -> {
                List<MouvementStock> mouvements =
                        mouvementStockRepository.findByRemise_IdOrderByDateMouvementAscIdAsc(
                                remiseAcceptee.remiseId());
                assertThat(mouvements).hasSize(1);
                assertThat(mouvements.get(0).getTypeMouvement())
                        .isEqualTo(TypeMouvement.SORTIE);
                assertThat(mouvements.get(0).getQuantite()).isEqualTo(3);
                assertThat(mouvements.get(0).getRemise().getId())
                        .isEqualTo(remiseAcceptee.remiseId());
                return nombreMouvementsLieesAUneRemise(fixture.colisId());
            });
            assertThat(mouvementsLies).isEqualTo(1);
            Long soldeFinal = transaction.execute(status ->
                    mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                            fixture.colisId(), fixture.emplacementUnId()));
            Long tentativesFinales = transaction.execute(
                    status -> nombreTentatives(fixture.colisId()));
            assertThat(soldeFinal).isEqualTo(2);
            assertThat(tentativesFinales).isEqualTo(1);
        } finally {
            depart.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void uneErreurSurLaDeuxiemeSortieAnnuleTouteLaRemiseMultiEmplacements() {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        Fixture fixture = transaction.execute(status -> creerFixture(6));
        authentifier(fixture.email());
        mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colisId(), 3, null,
                fixture.emplacementUnId(), null, null, "multi-seed-a-" + UUID.randomUUID());
        mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colisId(), 3, null,
                fixture.emplacementDeuxId(), null, null, "multi-seed-b-" + UUID.randomUUID());
        String cleRemise = "rollback-multi-" + UUID.randomUUID();
        AtomicInteger sorties = new AtomicInteger();

        doAnswer(invocation -> {
            if (sorties.incrementAndGet() == 1) {
                return invocation.callRealMethod();
            }
            throw new IllegalStateException("Échec simulé de la deuxième sortie Stock.");
        }).when(mouvementStockServiceSpy).creer(
                eq(TypeMouvement.SORTIE), eq(fixture.colisId()), anyInt(),
                anyLong(), isNull(), isNull(), anyLong(), anyString());

        assertThatThrownBy(() -> remiseColisService.remettre(
                demande(fixture, 4, cleRemise,
                        allocation(fixture.emplacementUnId(), 2),
                        allocation(fixture.emplacementDeuxId(), 2)),
                CODE_RETRAIT))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("deuxième sortie");

        Long remises = transaction.execute(status -> nombreRemises(fixture.colisId()));
        Long mouvementsLies = transaction.execute(
                status -> nombreMouvementsLieesAUneRemise(fixture.colisId()));
        Long remisesAvecLaCle = transaction.execute(
                status -> nombreRemisesParCle(cleRemise));
        Long soldeUn = transaction.execute(status ->
                mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                        fixture.colisId(), fixture.emplacementUnId()));
        Long soldeDeux = transaction.execute(status ->
                mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                        fixture.colisId(), fixture.emplacementDeuxId()));

        assertThat(sorties.get()).isEqualTo(2);
        assertThat(remises).isZero();
        assertThat(mouvementsLies).isZero();
        assertThat(remisesAvecLaCle).isZero();
        assertThat(soldeUn).isEqualTo(3);
        assertThat(soldeDeux).isEqualTo(3);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void conflitConcurrentDeCleEstRecupereApresRollbackEtContenuDifferentRefuse()
            throws Exception {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        Fixture premierFixture = transaction.execute(status -> creerFixture(5));
        Fixture secondFixture = transaction.execute(status -> creerFixture(5));
        String cle = "conflit-concurrent-" + UUID.randomUUID();
        CyclicBarrier lecturesInitiales = new CyclicBarrier(2);
        AtomicInteger nombreLectures = new AtomicInteger();
        doAnswer(invocation -> {
            List<RemiseColis> resultats = entityManager.createQuery(
                            "select r from RemiseColis r where r.cleIdempotence = :cle",
                            RemiseColis.class)
                    .setParameter("cle", invocation.getArgument(0))
                    .getResultList();
            Optional<RemiseColis> resultat = resultats.stream().findFirst();
            if (cle.equals(invocation.getArgument(0))
                    && nombreLectures.getAndIncrement() < 2) {
                lecturesInitiales.await(10, TimeUnit.SECONDS);
                return Optional.empty();
            }
            return resultat;
        }).when(remiseColisRepositorySpy).findByCleIdempotence(cle);

        CountDownLatch prets = new CountDownLatch(2);
        CountDownLatch depart = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> premier = executor.submit(() ->
                    tenterRemiseConcurrente(premierFixture, cle, prets, depart));
            Future<Boolean> second = executor.submit(() ->
                    tenterRemiseConcurrente(secondFixture, cle, prets, depart));
            assertThat(prets.await(5, TimeUnit.SECONDS)).isTrue();
            depart.countDown();

            assertThat(List.of(
                    premier.get(20, TimeUnit.SECONDS),
                    second.get(20, TimeUnit.SECONDS))).containsExactlyInAnyOrder(true, false);
            Long remises = transaction.execute(status ->
                    entityManager.createQuery(
                                    "select count(r) from RemiseColis r "
                                            + "where r.cleIdempotence = :cle",
                                    Long.class)
                            .setParameter("cle", cle)
                            .getSingleResult());
            assertThat(remises).isEqualTo(1);
        } finally {
            depart.countDown();
            executor.shutdownNow();
        }
    }

    private boolean tenterRemiseConcurrente(
            Fixture fixture, String cle, CountDownLatch prets, CountDownLatch depart) {
        authentifier(fixture.email());
        prets.countDown();
        try {
            if (!depart.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Délai de départ dépassé.");
            }
            return remiseColisService.remettre(demande(fixture, 2, cle), CODE_RETRAIT)
                    .estReussie();
        } catch (IllegalArgumentException conflit) {
            return false;
        } catch (Exception exception) {
            throw new RuntimeException(exception);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private RemiseOutcome tenterRemiseAvecCleDistincte(
            Fixture fixture,
            int quantite,
            String cle,
            CountDownLatch prets,
            CountDownLatch depart) {
        authentifier(fixture.email());
        prets.countDown();
        try {
            if (!depart.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Délai de départ dépassé.");
            }
            ResultatRemise resultat = remiseColisService.remettre(
                    demande(fixture, quantite, cle,
                            allocation(fixture.emplacementUnId(), quantite)),
                    CODE_RETRAIT);
            return new RemiseOutcome(
                    resultat.estReussie(),
                    resultat.tentative() == null ? null : resultat.tentative().getResultat(),
                    resultat.remise() == null ? null : resultat.remise().getId());
        } catch (Exception exception) {
            throw new RuntimeException(exception);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private Long remettreConcurremment(
            Fixture fixture, String cle, CountDownLatch prets, CountDownLatch depart) {
        authentifier(fixture.email());
        prets.countDown();
        try {
            if (!depart.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Délai de départ dépassé.");
            }
            return remiseColisService.remettre(demande(fixture, 2, cle), CODE_RETRAIT)
                    .remise().getId();
        } catch (Exception exception) {
            throw new RuntimeException(exception);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private Fixture creerFixture(int quantiteColis) {
        String suffix = UUID.randomUUID().toString();
        Lieu lieu = new Lieu("Lieu-" + suffix, "VILLE", null);
        entityManager.persist(lieu);
        Agence agence = new Agence(
                "Agence-" + suffix, "Adresse", "0991000001", "ACTIVE", lieu);
        entityManager.persist(agence);
        Utilisateur utilisateur = new Utilisateur(
                "Nom", "Postnom", "Prenom", "0991000003",
                suffix + "@example.test", "hash-test", "ACTIF", LocalDateTime.now());
        entityManager.persist(utilisateur);
        Role role = roleRepository.findByCode("AGENT_STOCK").orElseGet(() -> {
            Role nouveauRole = new Role("AGENT_STOCK", "AGENT_STOCK", null);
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
        Contact contact = new Contact(
                "Contact", "Test", "0991000004", "Adresse", lieu);
        entityManager.persist(contact);
        TypeColis typeColis = new TypeColis("Type-" + suffix, null, "ACTIVE", null);
        entityManager.persist(typeColis);
        Expedition expedition = new Expedition(
                BigDecimal.ZERO, null, contact, agence, utilisateur, LocalDateTime.now());
        entityManager.persist(expedition);
        Colis colis = new Colis(
                "COLIS-" + suffix, "Carton", quantiteColis, null, "ENREGISTRE",
                LocalDateTime.now(), null, typeColis, expedition, lieu, contact, null);
        colis.setVerificateurCodeRetrait(codeRetraitHmac.genererVerificateur(CODE_RETRAIT));
        entityManager.persist(colis);
        entityManager.flush();
        authentifier(utilisateur.getEmail());
        Emplacement emplacementUn = emplacementService.creer(
                agence.getId(), "DEPOT-A-" + suffix, "Réception", null);
        Emplacement emplacementDeux = emplacementService.creer(
                agence.getId(), "DEPOT-B-" + suffix, "Réserve", null);
        entityManager.flush();

        return new Fixture(colis.getId(), utilisateur.getEmail(), agence.getId(),
                emplacementUn.getId(), emplacementDeux.getId());
    }

    private Affectation affectation(Fixture fixture) {
        return entityManager.createQuery(
                        "select a from Affectation a "
                                + "where a.utilisateur.email = :email",
                        Affectation.class)
                .setParameter("email", fixture.email())
                .getSingleResult();
    }

    private Role obtenirRole(String code) {
        return roleRepository.findByCode(code).orElseGet(() -> {
            Role role = new Role(code, code, null);
            entityManager.persist(role);
            entityManager.flush();
            return role;
        });
    }

    private Agence creerAgence(String suffixe) {
        String unique = suffixe + "-" + UUID.randomUUID();
        Lieu lieu = new Lieu("Lieu-" + unique, "VILLE", null);
        entityManager.persist(lieu);
        Agence agence = new Agence(
                "Agence-" + unique, "Adresse", "0991000001", "ACTIVE", lieu);
        entityManager.persist(agence);
        entityManager.flush();
        return agence;
    }

    private Agence transfererStockApresDechargement(Fixture fixture) {
        Agence agenceOrigine = entityManager.find(Agence.class, fixture.agenceId());
        enregistrerDechargementReel(
                fixture,
                agenceOrigine,
                agenceOrigine,
                null,
                fixture.emplacementUnId());
        Agence agenceActuelle = creerAgence("agence-stock-actuelle");
        Emplacement emplacementActuel = creerEmplacement(agenceActuelle, "stock-actuel");
        transfererStock(fixture, agenceOrigine, fixture.emplacementUnId(),
                agenceActuelle, emplacementActuel);
        return agenceActuelle;
    }

    private void transfererStock(
            Fixture fixture,
            Agence agenceDepart,
            Long emplacementDepartId,
            Agence agenceArrivee,
            Emplacement emplacementArrivee) {
        affectation(fixture).setAgence(agenceDepart);
        mouvementStockService.creer(
                TypeMouvement.SORTIE,
                fixture.colisId(),
                1,
                emplacementDepartId,
                null,
                null,
                null,
                "transfert-sortie-" + UUID.randomUUID());

        affectation(fixture).setAgence(agenceArrivee);
        mouvementStockService.creer(
                TypeMouvement.ENTREE,
                fixture.colisId(),
                1,
                null,
                emplacementArrivee.getId(),
                null,
                null,
                "transfert-entree-" + UUID.randomUUID());
    }

    private Emplacement emplacementPourAgence(Agence agence) {
        return entityManager.createQuery(
                        "select e from Emplacement e "
                                + "where e.agence.id = :agenceId order by e.id",
                        Emplacement.class)
                .setParameter("agenceId", agence.getId())
                .setMaxResults(1)
                .getSingleResult();
    }

    private Emplacement creerEmplacement(Agence agence, String prefixe) {
        Emplacement emplacement = new Emplacement(
                "DEPOT-" + UUID.randomUUID(), prefixe, null,
                StatutEmplacement.ACTIF, agence);
        entityManager.persist(emplacement);
        entityManager.flush();
        return emplacement;
    }

    private OperationColis enregistrerDechargementReel(
            Fixture fixture,
            Agence agenceDepart,
            Agence agenceArrivee,
            Long emplacementEmbarquementId,
            Long emplacementReceptionId) {
        String suffixe = UUID.randomUUID().toString();
        Bus bus = new Bus(
                "BUS-" + suffixe.substring(0, 12), "Marque", "Modele", 50, "ACTIF");
        Itineraire itineraire = new Itineraire("Itineraire-" + suffixe, null, "ACTIF");
        entityManager.persist(bus);
        entityManager.persist(itineraire);
        Transport transport = new Transport(
                "TRANSPORT-" + suffixe, null, null, null, null, "EN_COURS", null,
                bus, itineraire, agenceDepart, agenceArrivee);
        entityManager.persist(transport);

        TransportArret arretDepart = new TransportArret(
                transport, agenceDepart.getLieu(), 1, TypeArret.DEPART,
                null, null, null);
        arretDepart.enregistrerPassage(1, LocalDateTime.now());
        TransportArret arretArrivee = new TransportArret(
                transport, agenceArrivee.getLieu(), 2, TypeArret.ARRIVEE,
                null, null, null);
        entityManager.persist(arretDepart);
        entityManager.persist(arretArrivee);

        Colis colis = entityManager.find(Colis.class, fixture.colisId());
        ColisTransport participation = new ColisTransport(
                colis, transport, arretArrivee, 1, null);
        entityManager.persist(participation);
        entityManager.flush();

        affectation(fixture).setAgence(agenceDepart);
        if (emplacementEmbarquementId == null) {
            operationColisService.embarquer(
                    participation.getId(),
                    arretDepart.getId(),
                    1,
                    null,
                    "embarquement-" + suffixe,
                    agenceDepart.getId());
        } else {
            operationColisService.embarquer(
                    participation.getId(),
                    arretDepart.getId(),
                    1,
                    emplacementEmbarquementId,
                    null,
                    "embarquement-" + suffixe);
        }

        LocalDateTime maintenantDepart = LocalDateTime.now();
        transport.enregistrerDepartReel(maintenantDepart);
        arretArrivee.enregistrerPassage(2, maintenantDepart);
        transport.enregistrerArriveeReelle(maintenantDepart);
        entityManager.flush();

        affectation(fixture).setAgence(agenceArrivee);
        return operationColisService.decharger(
                participation.getId(),
                arretArrivee.getId(),
                1,
                true,
                emplacementReceptionId,
                null,
                "dechargement-" + suffixe);
    }

    private void enregistrerParticipationTransportSansOperation(Fixture fixture) {
        creerParticipationTransport(
                fixture, entityManager.find(Agence.class, fixture.agenceId()));
        entityManager.flush();
    }

    private ColisTransport creerParticipationTransport(Fixture fixture, Agence agenceArrivee) {
        String suffixe = UUID.randomUUID().toString();
        Bus bus = new Bus(
                "BUS-" + suffixe.substring(0, 12), "Marque", "Modele", 50, "ACTIF");
        Itineraire itineraire = new Itineraire("Itineraire-" + suffixe, null, "ACTIF");
        entityManager.persist(bus);
        entityManager.persist(itineraire);
        Agence agenceOrigine = entityManager.find(Agence.class, fixture.agenceId());
        Transport transport = new Transport(
                "TRANSPORT-" + suffixe, null, null, null, null, "EN_COURS", null,
                bus, itineraire, agenceOrigine, agenceArrivee);
        entityManager.persist(transport);
        TransportArret arret = new TransportArret(
                transport, agenceArrivee.getLieu(), 1, TypeArret.ARRIVEE,
                null, null, null);
        arret.enregistrerPassage(1, LocalDateTime.now());
        entityManager.persist(arret);
        Colis colis = entityManager.find(Colis.class, fixture.colisId());
        ColisTransport participation = new ColisTransport(
                colis, transport, arret, 1, null);
        entityManager.persist(participation);
        entityManager.flush();
        return participation;
    }

    private void refuserRemiseSansMutation(Fixture fixture, String clePrefixe) {
        assertThatThrownBy(() -> remiseColisService.remettre(
                demande(fixture, 1, clePrefixe + "-" + UUID.randomUUID()), CODE_RETRAIT))
                .isInstanceOf(AccessDeniedException.class);
        verifierAucuneMutation(fixture);
    }

    private void verifierAucuneMutation(Fixture fixture) {
        assertThat(nombreRemises(fixture.colisId())).isZero();
        assertThat(nombreTentatives(fixture.colisId())).isZero();
        assertThat(nombreMouvementsLieesAUneRemise(fixture.colisId())).isZero();
    }

    private void ajouterStock(Fixture fixture, Long emplacementId, int quantite) {
        mouvementStockService.creer(
                TypeMouvement.ENTREE,
                fixture.colisId(),
                quantite,
                null,
                emplacementId,
                null,
                null,
                "stock-initial-" + UUID.randomUUID());
    }

    private CreerRemiseRequest demande(
            Fixture fixture, int quantite, String cle,
            AllocationRemiseStock... allocations) {
        return new CreerRemiseRequest(
                fixture.colisId(), quantite, "Réceptionnaire", "0991234567",
                null, cle, List.of(allocations));
    }

    private AllocationRemiseStock allocation(Long emplacementId, int quantite) {
        return new AllocationRemiseStock(emplacementId, quantite);
    }

    private Long nombreRemises(Long colisId) {
        return entityManager.createQuery(
                        "select count(r) from RemiseColis r where r.colis.id = :colisId",
                        Long.class)
                .setParameter("colisId", colisId)
                .getSingleResult();
    }

    private Long nombreRemisesParCle(String cleIdempotence) {
        return entityManager.createQuery(
                        "select count(r) from RemiseColis r "
                                + "where r.cleIdempotence = :cleIdempotence",
                        Long.class)
                .setParameter("cleIdempotence", cleIdempotence)
                .getSingleResult();
    }

    private Long nombreTentatives(Long colisId) {
        return entityManager.createQuery(
                        "select count(t) from TentativeRemise t where t.colis.id = :colisId",
                        Long.class)
                .setParameter("colisId", colisId)
                .getSingleResult();
    }

    private Long nombreMouvementsLieesAUneRemise(Long colisId) {
        return entityManager.createQuery(
                        "select count(m) from MouvementStock m "
                                + "where m.colis.id = :colisId and m.remise is not null",
                        Long.class)
                .setParameter("colisId", colisId)
                .getSingleResult();
    }

    private void authentifier(String email) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(email, "test", List.of()));
    }

    private record Fixture(
            Long colisId,
            String email,
            Long agenceId,
            Long emplacementUnId,
            Long emplacementDeuxId) {
    }

    private record RemiseOutcome(
            boolean reussie,
            ResultatTentativeRemise resultat,
            Long remiseId) {
    }
}
