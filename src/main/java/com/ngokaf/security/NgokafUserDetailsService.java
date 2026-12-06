package com.ngokaf.security;

import com.ngokaf.entity.Utilisateur;
import com.ngokaf.repository.UtilisateurRepository;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

@Service
public class NgokafUserDetailsService implements UserDetailsService {

    private static final String STATUT_ACTIF = "ACTIF";

    private final UtilisateurRepository utilisateurRepository;

    public NgokafUserDetailsService(UtilisateurRepository utilisateurRepository) {
        this.utilisateurRepository = utilisateurRepository;
    }

    @Override
    public UserDetails loadUserByUsername(String email) throws UsernameNotFoundException {
        if (email == null || email.isBlank()) {
            throw new UsernameNotFoundException("Utilisateur introuvable.");
        }

        Utilisateur utilisateur = utilisateurRepository.findByEmail(email)
                .orElseThrow(() -> new UsernameNotFoundException("Utilisateur introuvable."));
        if (!STATUT_ACTIF.equals(utilisateur.getStatut())) {
            throw new DisabledException("Le compte utilisateur n'est pas actif.");
        }

        return new NgokafUserPrincipal(
                utilisateur.getId(), utilisateur.getEmail(), utilisateur.getMotDePasse());
    }
}
