package com.capstone.claims;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class DemoFixtures implements ApplicationRunner {
    static final List<String> CASES=List.of("clean","network-tariff","unbundling","tax-total","waiting-dates");
    private final ReviewService review;
    private final ReviewStore store;
    private final boolean seedOnStart;

    DemoFixtures(ReviewService review,ReviewStore store,@Value("${audit.demo.seed:false}") boolean seedOnStart) {
        this.review=review; this.store=store; this.seedOnStart=seedOnStart;
    }

    @Override
    public void run(ApplicationArguments args) throws IOException {
        if(seedOnStart) seed();
    }

    @Transactional
    public synchronized int seed() throws IOException {
        int inserted=0;
        for(int i=0;i<30;i++) {
            String ref="SYNTHETIC-"+String.format(java.util.Locale.ROOT,"%02d",i+1);
            if(store.hasReference(ref)) continue;
            String name=CASES.get(i%CASES.size());
            var created=review.submit(ref,"Uploaded bill",null,fixture(name,"bill"),fixture(name,"policy"));
            store.dateSeed(created.claim().id(),java.time.Instant.now().minus(30L-i,java.time.temporal.ChronoUnit.DAYS));
            inserted++;
        }
        return inserted;
    }

    static String fixture(String name,String kind) throws IOException {
        try(var input=new ClassPathResource("demo/review/"+name+"-"+kind+".txt").getInputStream()) {
            return new String(input.readAllBytes(),StandardCharsets.UTF_8);
        }
    }
}
