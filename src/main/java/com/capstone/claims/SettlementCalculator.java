package com.capstone.claims;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
class SettlementCalculator {
    record Options(String roomType, BigDecimal coPayPercent, BigDecimal sumInsured, Boolean excludeFlagged) {}
    record Step(String label, BigDecimal amountChange, BigDecimal remaining, List<String> affectedLineIds,
                String reason, ReviewEngine.Source clause) {}
    record Result(BigDecimal billed, BigDecimal payable, boolean complete, List<Step> steps, List<String> missing) {}
    interface SettlementStep { void apply(Working state); }

    private final DemoCatalog catalog;
    private final List<SettlementStep> steps = List.of(new NonPayableItems(),new RoomRentProportionateDeduction(),
            new SubLimits(),new Deductible(),new CoPay(),new SumInsuredCap());
    SettlementCalculator(DemoCatalog catalog) { this.catalog = catalog; }

    Result simulate(ReviewEngine.Snapshot snapshot, Options options, Set<String> dismissed) {
        if (options == null) options = new Options(null,null,null,false);
        validate(options.coPayPercent, BigDecimal.valueOf(100), "Co-pay percentage");
        validate(options.sumInsured, BigDecimal.valueOf(999999999999L), "Sum insured");
        if (options.roomType != null && !Set.of("standard","private","shared").contains(options.roomType)) {
            throw new IllegalArgumentException("Choose standard, private, or shared room.");
        }
        var state = new Working(snapshot, options, dismissed, catalog);
        steps.forEach(step -> step.apply(state));
        return new Result(snapshot.billed(), state.missing.isEmpty() ? state.balance : null, state.missing.isEmpty(),
                List.copyOf(state.steps), List.copyOf(state.missing));
    }

    private static void validate(BigDecimal value, BigDecimal maximum, String name) {
        if (value != null && (value.signum() < 0 || value.compareTo(maximum) > 0 || value.stripTrailingZeros().scale() > 2)) {
            throw new IllegalArgumentException(name + " must be between 0 and " + maximum + " with at most two decimals.");
        }
    }

    private static final class Working {
        final ReviewEngine.Snapshot review;
        final Options options;
        final Set<String> dismissed;
        final DemoCatalog catalog;
        final Map<String,BigDecimal> allowed = new LinkedHashMap<>();
        final List<Step> steps = new ArrayList<>();
        final List<String> missing = new ArrayList<>();
        BigDecimal balance;
        Working(ReviewEngine.Snapshot review, Options options, Set<String> dismissed, DemoCatalog catalog) {
            this.review=review; this.options=options; this.dismissed=dismissed; this.catalog=catalog;
            this.balance=review.billed();
            review.charges().forEach(line -> allowed.put(line.id(),line.amount()));
        }
        BigDecimal field(String key) { return ReviewEngine.number(review.fields().get(key)); }
        void add(String label, BigDecimal deduction, List<String> ids, String detail, String clause) {
            var delta=ReviewEngine.money(deduction).min(balance).negate();
            balance=balance.add(delta);
            steps.add(new Step(label,delta,balance,ids,detail,review.fields().get(clause)));
        }
        void missing(String label, String key) {
            missing.add(label);
            add(label,BigDecimal.ZERO,List.of(),"Could not determine from the supplied policy or bill.",key);
        }
        BigDecimal deduct(String id, BigDecimal amount) {
            var actual=ReviewEngine.money(amount).min(allowed.get(id));
            allowed.compute(id,(key,before)->before.subtract(actual));
            return actual;
        }
    }

    static final class NonPayableItems implements SettlementStep {
        public void apply(Working w) {
            Set<String> codes = new HashSet<>();
            String explicit = ReviewEngine.value(w.review.fields().get("non payable codes"));
            for(String code : explicit.toUpperCase(Locale.ROOT).split(",")) if(!code.isBlank()) codes.add(code.strip());
            Set<String> flagged = new HashSet<>();
            if (Boolean.TRUE.equals(w.options.excludeFlagged)) w.review.findings().stream()
                    .filter(f->f.points()>0 && !w.dismissed.contains(f.id())).forEach(f->flagged.addAll(f.chargeIds()));
            var affected = w.review.charges().stream().filter(line->codes.contains(line.code())||flagged.contains(line.id())).toList();
            var deduction = affected.stream().map(line->w.deduct(line.id(),line.amount())).reduce(BigDecimal.ZERO,BigDecimal::add);
            w.add("Non-payable items",deduction,affected.stream().map(ReviewEngine.ChargeLine::id).toList(),
                    "Explicit non-payable codes and any flagged items included by the simulation override.","non payable codes");
        }
    }
    static final class RoomRentProportionateDeduction implements SettlementStep {
        public void apply(Working w) {
            var rooms = w.review.charges().stream().filter(line->line.category().equals("room")).toList();
            if (rooms.isEmpty()) { w.add("Room rent",BigDecimal.ZERO,List.of(),"No room charge was extracted.","eligible room rent"); return; }
            var eligible = w.field("eligible room rent");
            var actual = w.field("actual room rent");
            if (w.options.roomType!=null) actual = w.catalog.decimal("room."+w.options.roomType);
            if (eligible==null || actual==null) {w.missing("Room rent","eligible room rent"); return;}
            if (actual.signum()==0 || actual.compareTo(eligible)<=0) {
                w.add("Room rent",BigDecimal.ZERO,List.of(),"Actual room rent is zero or within the cap.","eligible room rent"); return;
            }
            var ratio=BigDecimal.ONE.subtract(eligible.divide(actual,12,RoundingMode.HALF_UP));
            var categories = new HashSet<String>();
            for(String name : ReviewEngine.value(w.review.fields().get("proportionate categories")).split(",")) {
                if(!name.isBlank()) categories.add(ReviewEngine.normalized(name));
            }
            categories.removeAll(Set.of("medicine","medicines","consumable","consumables"));
            categories.add("room");
            var lines=w.review.charges().stream().filter(line->categories.contains(line.category())).toList();
            var deduction=lines.stream().map(line->w.deduct(line.id(),w.allowed.get(line.id()).multiply(ratio))).reduce(BigDecimal.ZERO,BigDecimal::add);
            w.add("Room rent",deduction,lines.stream().map(ReviewEngine.ChargeLine::id).toList(),
                    "Eligible "+eligible+" / actual "+actual+" per day. Reduction "+ratio.movePointRight(2).setScale(2,RoundingMode.HALF_UP)+"% on eligible categories.",
                    "eligible room rent");
        }
    }
    static final class SubLimits implements SettlementStep {
        public void apply(Working w) {
            BigDecimal cap=w.field("procedure sub limit");
            String code=ReviewEngine.value(w.review.fields().get("sub limit code")).toUpperCase(Locale.ROOT);
            if(cap==null) {w.add("Sub-limit",BigDecimal.ZERO,List.of(),"No procedure sub-limit is stated.","procedure sub limit"); return;}
            if(code.isBlank()) {w.missing("Sub-limit","sub limit code");return;}
            BigDecimal remaining=cap;
            BigDecimal deduction=BigDecimal.ZERO;
            List<String> ids=new ArrayList<>();
            for(var line:w.review.charges()) {
                if(!line.code().equals(code)) continue;
                BigDecimal current=w.allowed.get(line.id());
                BigDecimal keep=current.min(remaining);
                remaining=remaining.subtract(keep);
                if(current.compareTo(keep)>0) { deduction=deduction.add(w.deduct(line.id(),current.subtract(keep))); ids.add(line.id()); }
            }
            w.add("Sub-limit",deduction,ids,"Combined cap for "+code+" is INR "+cap+".","procedure sub limit");
        }
    }
    static final class Deductible implements SettlementStep {
        public void apply(Working w) {
            var amount=w.field("deductible");
            if(amount==null) {w.missing("Deductible","deductible"); return;}
            w.add("Deductible",amount,List.of(),"Policy deductible of INR "+amount+".","deductible");
        }
    }
    static final class CoPay implements SettlementStep {
        public void apply(Working w) {
            var rate=w.options.coPayPercent == null ? w.field("co pay") : w.options.coPayPercent;
            if(rate==null || rate.compareTo(BigDecimal.valueOf(100))>0) {w.missing("Co-pay","co pay"); return;}
            w.add("Co-pay",w.balance.multiply(rate).movePointLeft(2),List.of(),rate+"% of the remaining eligible charges.","co pay");
        }
    }
    static final class SumInsuredCap implements SettlementStep {
        public void apply(Working w) {
            var cap=w.options.sumInsured == null ? w.field("sum insured") : w.options.sumInsured;
            if(cap==null) {w.missing("Sum insured","sum insured"); return;}
            w.add("Sum insured",w.balance.subtract(cap).max(BigDecimal.ZERO),List.of(),"Remaining sum insured is INR "+cap+".","sum insured");
        }
    }
}
