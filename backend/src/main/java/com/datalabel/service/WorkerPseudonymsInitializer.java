package com.datalabel.service;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/** Creates (or checks) the feed pseudonym secret at startup instead of on the first feed request. */
@Component
public class WorkerPseudonymsInitializer implements ApplicationRunner {
    private final WorkerPseudonyms pseudonyms;

    public WorkerPseudonymsInitializer(WorkerPseudonyms pseudonyms) { this.pseudonyms = pseudonyms; }

    @Override
    public void run(ApplicationArguments args) { pseudonyms.initialize(); }
}
