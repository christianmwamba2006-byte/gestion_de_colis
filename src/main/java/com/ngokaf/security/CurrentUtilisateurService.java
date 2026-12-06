package com.ngokaf.security;

import com.ngokaf.entity.Utilisateur;
import com.ngokaf.repository.UtilisateurRepository;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

@Component
public class CurrentUtilisateurService {

    private static final String STATUT_ACTIF = "ACTIF";

    private final UtilisateurRepository utilisateurRepository;

    public CurrentUtilisateurService(UtilisateurRepository utilisateurRepository) {
        this.utilisateurRepository = utilisateurRepository;
    }

    public Utilisateur requireAuthenticatedUtilisateur() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken) {
            throw new AccessDeniedException("Une authentification est requise.");
        }

        Object principal = authentication.getPrincipal();
        if (principal instanceof NgokafUserPrincipal utilisateurPrincipal) {
            return trouverUtilisateurActifParId(utilisateurPrincipal.getUtilisateurId());
        }
        if (principal instanceof Utilisateur utilisateur && utilisateur.getId() != null) {
            return trouverUtilisateurActifParId(utilisateur.getId());
        }

        Utilisateur utilisateur = utilisateurRepository.findByEmail(authentication.getName())
                .orElseThrow(() -> new AccessDeniedException(
                        "L'identité authentifiée ne correspond à aucun utilisateur."));
        return verifierCompteActif(utilisateur);
    }

    private Utilisateur trouverUtilisateurActifParId(Long utilisateurId) {
        if (utilisateurId == null) {
            throw new AccessDeniedException(
                    "L'identité authentifiée ne correspond à aucun utilisateur.");
        }
        Utilisateur utilisateur = utilisateurRepository.findById(utilisateurId)
                .orElseThrow(() -> new AccessDeniedException(
                        "L'utilisateur authentifié n'existe plus."));
        return verifierCompteActif(utilisateur);
    }

    private Utilisateur verifierCompteActif(Utilisateur utilisateur) {
        if (!STATUT_ACTIF.equals(utilisateur.getStatut())) {
            SecurityContextHolder.clearContext();
            throw new AccessDeniedException("Le compte utilisateur n'est pas actif.");
        }
        return utilisateur;
    }
}
