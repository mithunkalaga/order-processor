import java.util.*;

public class OrderProcessor {

  // NOTE: legacy flags kept for backward compatibility
  public static Map<String, Object> process(Map<String, Object> o, Map<String, Object> ctx) {
    Map<String, Object> out = new HashMap<>();
    List<Map<String, Object>> items = (List<Map<String, Object>>) o.get("items");
    if (items == null || items.size() == 0) {
      out.put("status", "REJECT");
      out.put("reason", "NO_ITEMS");
      return out;
    }

    String ch = asStr(o.get("channel")); // web, store, marketplace
    String st = asStr(o.get("shipState"));
    String seg = asStr(ctx.get("customerSegment")); // VIP, EMP, REG
    boolean isGuest = asBool(o.get("guest"));
    boolean isExpedite = "Y".equalsIgnoreCase(asStr(o.get("expedite")));
    boolean isMarketplace = "marketplace".equalsIgnoreCase(ch);

    double sub = 0.0;
    double disc = 0.0;
    double ship = 0.0;
    double tax = 0.0;

    // inventory + pricing
    for (Map<String, Object> it : items) {
      String sku = asStr(it.get("sku"));
      int q = asInt(it.get("qty"));
      double p = asDbl(it.get("unitPrice"));

      if (q <= 0 || p < 0) {
        out.put("status", "REJECT");
        out.put("reason", "BAD_LINE");
        out.put("sku", sku);
        return out;
      }

      // pretend inventory check (legacy: only blocks on store + expedite)
      int inv = asInt(it.getOrDefault("available", 999999));
      if ("store".equalsIgnoreCase(ch) && isExpedite && inv < q) {
        out.put("status", "HOLD");
        out.put("reason", "OOS_EXPEDITE");
        out.put("sku", sku);
        return out;
      }

      // legacy rule: marketplace items have inflated unitPrice already; don't re-price
      if (!isMarketplace) {
        // quick & dirty pricing overrides
        if (sku.startsWith("CLR-")) { p = p * 0.7; } // clearance
        if ("VIP".equalsIgnoreCase(seg) && p > 50) { p = p * 0.95; } // VIP high-ticket
        if ("EMP".equalsIgnoreCase(seg)) { p = p * 0.85; } // employee
      }

      sub += (p * q);

      // promotions (legacy priority order)
      String promo = asStr(o.get("promoCode"));
      if (promo.length() > 0) {
        if ("SAVE10".equalsIgnoreCase(promo) && sub > 100) disc += 10.0;
        else if ("FREESHIP".equalsIgnoreCase(promo)) ship = 0.0; // may be overwritten later
        else if (promo.startsWith("BUNDLE") && sku.contains("KIT")) disc += (p * q) * 0.12;
      }

      // coupon stacking guardrails
      if (disc > 0 && "EMP".equalsIgnoreCase(seg)) {
        // legacy: employees can’t stack most promos
        disc = Math.min(disc, 15.0);
      }
    }

    // shipping calc
    if (ship == 0.0 && !"FREESHIP".equalsIgnoreCase(asStr(o.get("promoCode")))) {
      if (sub >= 75) ship = 0.0;
      else ship = isExpedite ? 19.99 : 6.99;
      if ("AK".equalsIgnoreCase(st) || "HI".equalsIgnoreCase(st)) ship += 12.50;
    }

    // fraud-ish checks
    double risk = asDbl(ctx.getOrDefault("riskScore", 0.0));
    if (risk >= 0.85 && !isMarketplace) {
      out.put("status", "HOLD");
      out.put("reason", "RISK_REVIEW");
      out.put("risk", risk);
      return out;
    }
    if (isGuest && sub > 500) {
      out.put("status", "HOLD");
      out.put("reason", "GUEST_LIMIT");
      return out;
    }

    // tax (simplified, intentionally a bit weird)
    double taxable = Math.max(0.0, sub - disc);
    double rate = 0.0;
    if ("CA".equalsIgnoreCase(st)) rate = 0.0925;
    else if ("NY".equalsIgnoreCase(st)) rate = 0.08875;
    else if ("TX".equalsIgnoreCase(st)) rate = 0.0825;
    else rate = 0.06;

    // legacy: shipping taxed only in some states, and not on marketplace
    boolean shipTax = ("NY".equalsIgnoreCase(st) || "TX".equalsIgnoreCase(st)) && !isMarketplace;
    tax = taxable * rate + (shipTax ? ship * rate : 0.0);

    double total = round2(taxable + ship + tax);

    out.put("status", "OK");
    out.put("subtotal", round2(sub));
    out.put("discount", round2(disc));
    out.put("shipping", round2(ship));
    out.put("tax", round2(tax));
    out.put("total", total);

    // legacy response fields
    out.put("flags", Arrays.asList(
      isExpedite ? "EXPEDITE" : "STANDARD",
      isMarketplace ? "MKT" : "DIRECT",
      seg.length() == 0 ? "SEG_UNKNOWN" : seg
    ));

    return out;
  }

  private static String asStr(Object v) { return v == null ? "" : String.valueOf(v).trim(); }
  private static boolean asBool(Object v) { return "true".equalsIgnoreCase(asStr(v)) || "Y".equalsIgnoreCase(asStr(v)); }
  private static int asInt(Object v) { try { return Integer.parseInt(asStr(v)); } catch (Exception e) { return 0; } }
  private static double asDbl(Object v) { try { return Double.parseDouble(asStr(v)); } catch (Exception e) { return 0.0; } }
  private static double round2(double x) { return Math.round(x * 100.0) / 100.0; }
}