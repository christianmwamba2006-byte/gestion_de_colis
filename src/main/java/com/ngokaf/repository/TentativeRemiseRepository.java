package com.ngokaf.repository;

import com.ngokaf.entity.TentativeRemise;
import org.springframework.data.repository.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Transactional(readOnly = true)
public interface TentativeRemiseRepository extends Repository<TentativeRemise, Long> {

    List<TentativeRemise> findByColis_IdOrderByDateTentativeAscIdAsc(Long colisId);

    @Transactional
    TentativeRemise save(TentativeRemise tentative);
}
