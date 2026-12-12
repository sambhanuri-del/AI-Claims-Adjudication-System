package com.capstone.claims;

import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/claims/history")
class HistoryController {
    record HospitalOption(String id, String name, String city) {}
    record HospitalCount(String name, long reports, long flagged) {}
    record Summary(long reportCount, List<ReviewStore.Metric> riskLevels, List<ReviewStore.Metric> findings,
                   List<ReviewStore.Metric> flaggedTrend, List<ReviewStore.Payable> payableTrend,
                   List<HospitalCount> hospitals) {}
    record History(List<ReviewStore.HistoryRow> reports, Summary summary) {}

    private final ReviewStore store;
    private final DemoCatalog catalog;

    HistoryController(ReviewStore store, DemoCatalog catalog) {
        this.store = store;
        this.catalog = catalog;
    }

    @GetMapping("/hospitals")
    List<HospitalOption> hospitals() {
        return catalog.hospitals().stream()
                .map(hospital -> new HospitalOption(hospital.id(), hospital.name(), hospital.city()))
                .sorted(java.util.Comparator.comparing(HospitalOption::name))
                .toList();
    }

    @GetMapping
    History history(@RequestParam(required = false) String hospital,
                    @RequestParam(required = false) String hospitalName,
                    @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                    @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                    @RequestParam(required = false) String risk) {
        var result = store.dashboard(hospital, hospitalName, from, to, risk);
        var providers = store.historyHospitals(hospital, hospitalName, from, to, risk);
        return new History(store.history(hospital, hospitalName, from, to, risk),
                new Summary(result.claimCount(), result.distribution(), result.categories(), result.trend(),
                        result.payableTrend(), providers));
    }
}
