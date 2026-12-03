package com.northwind.investigator.investigation;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface InvestigationRepository extends JpaRepository<Investigation, String> {

    List<Investigation> findByUsernameOrderByCreatedAtDesc(String username, Pageable page);

    /**
     * Claims a paused investigation for resumption. Only one caller can succeed: the update applies
     * only while the investigation is still resumable.
     *
     * @return 1 if claimed, 0 if it was not awaiting clarification
     */
    @Modifying
    @Query("""
            update Investigation i
               set i.resumable = false,
                   i.state = com.northwind.investigator.investigation.ProcessingState.IN_PROGRESS,
                   i.clarificationRounds = i.clarificationRounds + 1,
                   i.investigatedText = :investigatedText,
                   i.finishedAt = null
             where i.id = :id and i.resumable = true""")
    int claimForResume(String id, String investigatedText);
}
