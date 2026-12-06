package com.ngokaf.service;

import com.ngokaf.entity.*;
import com.ngokaf.repository.MouvementStockRepository;
import com.ngokaf.repository.RemiseColisRepository;
import com.ngokaf.repository.RoleRepository;
import com.ngokaf.security.CodeRetraitHmac;
import jakarta.persistence.EntityManager;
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
                BigDecimal.ZERO, null, contact, agence, utilisateur);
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

        return new Fixture(colis.getId(), utilisateur.getEmail(),
                emplacementUn.getId(), emplacementDeux.getId());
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
            Long emplacementUnId,
            Long emplacementDeuxId) {
    }

    private record RemiseOutcome(
            boolean reussie,
            ResultatTentativeRemise resultat,
            Long remiseId) {
    }
}
