package com.ngokaf.service;

import com.ngokaf.entity.RemiseColis;
import com.ngokaf.entity.TentativeRemise;

public record ResultatRemise(RemiseColis remise, TentativeRemise tentative) {

    public ResultatRemise {
        if ((remise == null) == (tentative == null)) {
            throw new IllegalArgumentException(
                    "Le résultat doit contenir exactement une remise ou une tentative.");
        }
    }

    public static ResultatRemise reussite(RemiseColis remise) {
        return new ResultatRemise(remise, null);
    }

    public static ResultatRemise echec(TentativeRemise tentative) {
        return new ResultatRemise(null, tentative);
    }

    public boolean estReussie() {
        return remise != null;
    }
}
