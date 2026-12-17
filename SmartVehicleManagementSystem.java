//DEPS org.springframework.boot:spring-boot-starter-web:3.3.5
//JAVA 21
// Run with JBang:  jbang SmartVehicleManagementSystem.java   then open http://localhost:8080
package com.example.fleet;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.Year;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

@SpringBootApplication(scanBasePackages = "com.example.fleet.nothing")
@Import({SmartVehicleManagementSystem.VehicleService.class,
         SmartVehicleManagementSystem.VehicleController.class,
         SmartVehicleManagementSystem.ApiErrors.class,
         SmartVehicleManagementSystem.PageController.class})
public class SmartVehicleManagementSystem {

    public static void main(String[] args) {
        SpringApplication.run(SmartVehicleManagementSystem.class, args);
    }

    /* =====================================================================
     *  DOMAIN
     * ===================================================================== */

    public enum Status { AVAILABLE, IN_USE, MAINTENANCE, OUT_OF_SERVICE }

    public static final List<String> TYPES = List.of("Car", "Van", "Truck", "Bus", "Motorbike");

    public record Vehicle(long id, String plate, String make, String model, int year, String type,
                          Status status, int mileage, int fuel, String driver, LocalDate nextService) {}

    public record VehicleRequest(String plate, String make, String model, Integer year, String type,
                                 String status, Integer mileage, Integer fuel, String driver,
                                 LocalDate nextService) {}

    public record Stats(int total, int available, int inUse, int maintenance, int outOfService,
                        int dueSoon, int avgFuel, long totalMileage, List<Vehicle> serviceQueue) {}

    /* =====================================================================
     *  SERVICE (thread-safe in-memory fleet store and business rules)
     * ===================================================================== */

    @Service
    public static class VehicleService {

        private final Map<Long, Vehicle> store = new ConcurrentHashMap<>();
        private final AtomicLong nextId = new AtomicLong(1);

        public VehicleService() {
            LocalDate today = LocalDate.now();
            create(new VehicleRequest("KA01MN4521", "Toyota", "Hiace", 2021, "Van", "AVAILABLE", 48250, 76, "Ravi Kumar", today.plusDays(12)));
            create(new VehicleRequest("KA05QW1180", "Tata", "Prima", 2019, "Truck", "IN_USE", 132400, 41, "Suresh Gowda", today.plusDays(3)));
            create(new VehicleRequest("KA03HJ9087", "Maruti Suzuki", "Swift", 2023, "Car", "AVAILABLE", 15320, 92, "Anita Rao", today.plusDays(75)));
            create(new VehicleRequest("KA09TR6612", "Ashok Leyland", "Viking", 2018, "Bus", "MAINTENANCE", 201870, 18, "", today.plusDays(20)));
            create(new VehicleRequest("KA02LK3344", "Honda", "Activa", 2022, "Motorbike", "IN_USE", 9800, 55, "Priya Nair", today.plusDays(40)));
            create(new VehicleRequest("KA04ZX7710", "Mahindra", "Bolero", 2017, "Car", "OUT_OF_SERVICE", 164500, 6, "", today.minusDays(4)));
        }

        public List<Vehicle> list(String search, String status, String type, String sort, String dir) {
            String q = clean(search).toLowerCase();
            String st = clean(status).toUpperCase();
            String tp = clean(type);

            Comparator<Vehicle> order = switch (clean(sort).isEmpty() ? "plate" : clean(sort)) {
                case "make" -> Comparator.comparing(Vehicle::make, String.CASE_INSENSITIVE_ORDER);
                case "mileage" -> Comparator.comparingInt(Vehicle::mileage);
                case "fuel" -> Comparator.comparingInt(Vehicle::fuel);
                case "service" -> Comparator.comparing(Vehicle::nextService);
                case "status" -> Comparator.comparingInt((Vehicle v) -> v.status().ordinal());
                default -> Comparator.comparing(Vehicle::plate, String.CASE_INSENSITIVE_ORDER);
            };

            return store.values().stream()
                    .filter(v -> st.isEmpty() || v.status().name().equals(st))
                    .filter(v -> tp.isEmpty() || v.type().equalsIgnoreCase(tp))
                    .filter(v -> q.isEmpty()
                            || v.plate().toLowerCase().contains(q)
                            || v.make().toLowerCase().contains(q)
                            || v.model().toLowerCase().contains(q)
                            || v.driver().toLowerCase().contains(q))
                    .sorted("desc".equalsIgnoreCase(dir) ? order.reversed() : order)
                    .toList();
        }

        public Vehicle get(long id) {
            return Optional.ofNullable(store.get(id))
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Vehicle not found"));
        }

        public synchronized Vehicle create(VehicleRequest r) {
            long id = nextId.get();
            Vehicle v = build(id, r);
            nextId.incrementAndGet();
            store.put(id, v);
            return v;
        }

        public synchronized Vehicle update(long id, VehicleRequest r) {
            get(id);
            Vehicle v = build(id, r);
            store.put(id, v);
            return v;
        }

        public synchronized void delete(long id) {
            if (store.remove(id) == null) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Vehicle not found");
            }
        }

        public List<String> types() {
            return TYPES;
        }

        public Stats stats() {
            List<Vehicle> all = List.copyOf(store.values());
            Map<Status, Long> counts = all.stream()
                    .collect(Collectors.groupingBy(Vehicle::status, Collectors.counting()));
            LocalDate horizon = LocalDate.now().plusDays(30);

            List<Vehicle> queue = all.stream()
                    .filter(v -> v.status() != Status.OUT_OF_SERVICE)
                    .filter(v -> !v.nextService().isAfter(horizon))
                    .sorted(Comparator.comparing(Vehicle::nextService))
                    .toList();

            int avgFuel = all.isEmpty() ? 0
                    : (int) Math.round(all.stream().mapToInt(Vehicle::fuel).average().orElse(0));

            return new Stats(
                    all.size(),
                    count(counts, Status.AVAILABLE),
                    count(counts, Status.IN_USE),
                    count(counts, Status.MAINTENANCE),
                    count(counts, Status.OUT_OF_SERVICE),
                    queue.size(),
                    avgFuel,
                    all.stream().mapToLong(Vehicle::mileage).sum(),
                    queue);
        }

        /* ---------- helpers ---------- */

        private Vehicle build(long id, VehicleRequest r) {
            String plate = required(r.plate(), "Registration plate is required.")
                    .toUpperCase().replaceAll("\\s+", "");
            String make = required(r.make(), "Make is required.");
            String model = required(r.model(), "Model is required.");

            int maxYear = Year.now().getValue() + 1;
            if (r.year() == null || r.year() < 1980 || r.year() > maxYear) {
                throw new IllegalArgumentException("Year must be between 1980 and " + maxYear + ".");
            }
            String type = clean(r.type());
            if (!TYPES.contains(type)) {
                throw new IllegalArgumentException("Choose a valid vehicle type.");
            }
            Status status = parseStatus(r.status());
            if (r.mileage() == null || r.mileage() < 0) {
                throw new IllegalArgumentException("Odometer cannot be negative.");
            }
            if (r.fuel() == null || r.fuel() < 0 || r.fuel() > 100) {
                throw new IllegalArgumentException("Fuel must be between 0 and 100 percent.");
            }
            if (r.nextService() == null) {
                throw new IllegalArgumentException("Next service date is required.");
            }
            for (Vehicle other : store.values()) {
                if (other.plate().equals(plate) && other.id() != id) {
                    throw new IllegalArgumentException("A vehicle with plate " + plate + " is already registered.");
                }
            }
            return new Vehicle(id, plate, make, model, r.year(), type, status,
                    r.mileage(), r.fuel(), clean(r.driver()), r.nextService());
        }

        private Status parseStatus(String value) {
            try {
                return Status.valueOf(clean(value).toUpperCase());
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Choose a valid status.");
            }
        }

        private static int count(Map<Status, Long> counts, Status s) {
            return counts.getOrDefault(s, 0L).intValue();
        }

        private static String clean(String s) {
            return s == null ? "" : s.trim();
        }

        private static String required(String s, String message) {
            String t = clean(s);
            if (t.isEmpty()) throw new IllegalArgumentException(message);
            return t;
        }
    }

    /* =====================================================================
     *  REST API
     * ===================================================================== */

    @RestController
    @RequestMapping("/api")
    public static class VehicleController {

        private final VehicleService service;

        public VehicleController(VehicleService service) {
            this.service = service;
        }

        @GetMapping("/vehicles")
        public List<Vehicle> list(@RequestParam(required = false) String search,
                                  @RequestParam(required = false) String status,
                                  @RequestParam(required = false) String type,
                                  @RequestParam(defaultValue = "plate") String sort,
                                  @RequestParam(defaultValue = "asc") String dir) {
            return service.list(search, status, type, sort, dir);
        }

        @GetMapping("/vehicles/{id}")
        public Vehicle get(@PathVariable long id) {
            return service.get(id);
        }

        @PostMapping("/vehicles")
        @ResponseStatus(HttpStatus.CREATED)
        public Vehicle create(@RequestBody VehicleRequest request) {
            return service.create(request);
        }

        @PutMapping("/vehicles/{id}")
        public Vehicle update(@PathVariable long id, @RequestBody VehicleRequest request) {
            return service.update(id, request);
        }

        @DeleteMapping("/vehicles/{id}")
        @ResponseStatus(HttpStatus.NO_CONTENT)
        public void delete(@PathVariable long id) {
            service.delete(id);
        }

        @GetMapping("/types")
        public List<String> types() {
            return service.types();
        }

        @GetMapping("/stats")
        public Stats stats() {
            return service.stats();
        }
    }

    @RestControllerAdvice
    public static class ApiErrors {

        @ExceptionHandler(IllegalArgumentException.class)
        public ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        }

        @ExceptionHandler(ResponseStatusException.class)
        public ResponseEntity<Map<String, String>> status(ResponseStatusException ex) {
            return ResponseEntity.status(ex.getStatusCode())
                    .body(Map.of("error", String.valueOf(ex.getReason())));
        }
    }

    @RestController
    public static class PageController {

        @GetMapping(value = "/", produces = MediaType.TEXT_HTML_VALUE)
        public String index() {
            return PAGE;
        }
    }

    /* =====================================================================
     *  FRONTEND (HTML + CSS + JavaScript)
     * ===================================================================== */

    static final String PAGE = """
<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>SmartFleet · Vehicle Management</title>
<style>
  :root {
    --bg: #f4f6fa; --card: #ffffff; --ink: #0f172a; --ink2: #475569; --muted: #94a3b8;
    --line: #e2e8f0; --hover: #f8fafc; --brand: #2563eb; --brand-s: #eff6ff;
    --side: #0f1b2d; --side2: #1a2a42;
    --ok: #15803d; --ok-s: #dcfce7;
    --info: #1d4ed8; --info-s: #dbeafe;
    --warn: #b45309; --warn-s: #fef3c7;
    --bad: #b91c1c; --bad-s: #fee2e2;
  }
  * { box-sizing: border-box; }
  [hidden] { display: none !important; }
  body {
    margin: 0; min-height: 100vh; display: flex; background: var(--bg); color: var(--ink);
    font-family: Inter, "Segoe UI", system-ui, -apple-system, Roboto, Arial, sans-serif;
    font-size: 14px; line-height: 1.5;
  }
  button, input, select { font: inherit; color: inherit; }
  :focus-visible { outline: 2px solid var(--brand); outline-offset: 2px; }

  /* Sidebar */
  .side {
    width: 232px; flex: none; background: var(--side); color: #cbd5e1; padding: 22px 16px;
    display: flex; flex-direction: column; gap: 26px; position: sticky; top: 0; height: 100vh;
  }
  .brand { display: flex; align-items: center; gap: 12px; padding: 4px 8px; }
  .logo {
    width: 36px; height: 36px; border-radius: 10px; display: grid; place-items: center;
    background: linear-gradient(135deg, #3b82f6, #22d3ee); color: #fff; font-weight: 800; font-size: 14px;
  }
  .bn { color: #fff; font-weight: 700; font-size: 15px; }
  .bs { font-size: 12px; color: #7d8ca3; }
  .nav { display: flex; flex-direction: column; gap: 4px; }
  .nav-btn {
    text-align: left; background: none; border: 0; color: #cbd5e1; padding: 10px 12px;
    border-radius: 8px; cursor: pointer; font-weight: 500;
  }
  .nav-btn:hover { background: rgba(255,255,255,0.05); color: #fff; }
  .nav-btn[aria-current="true"] { background: var(--side2); color: #fff; box-shadow: inset 3px 0 0 #3b82f6; }
  .side-foot { margin-top: auto; font-size: 12px; color: #6b7a90; padding: 0 8px; }

  /* Main */
  .main { flex: 1; min-width: 0; padding: 28px 34px 56px; }
  .topbar { display: flex; justify-content: space-between; align-items: flex-end; gap: 16px; flex-wrap: wrap; margin-bottom: 24px; }
  h1 { font-size: 24px; font-weight: 700; letter-spacing: -0.02em; margin: 0; }
  .sub { color: var(--ink2); margin: 2px 0 0; }

  .btn {
    height: 38px; padding: 0 16px; border-radius: 9px; border: 1px solid var(--line);
    background: var(--card); font-weight: 600; cursor: pointer; white-space: nowrap;
  }
  .btn:hover { background: var(--hover); }
  .btn.primary { background: var(--brand); border-color: var(--brand); color: #fff; }
  .btn.primary:hover { background: #1d4ed8; }
  .btn.ghost { background: transparent; border-color: transparent; color: var(--ink2); }
  .btn.ghost:hover { background: var(--brand-s); color: var(--brand); }
  .btn.danger-ghost:hover { background: var(--bad-s); color: var(--bad); }
  .btn.sm { height: 32px; padding: 0 12px; font-size: 13px; }

  .card { background: var(--card); border: 1px solid var(--line); border-radius: 14px; }

  /* KPI cards */
  .kpis { display: grid; grid-template-columns: repeat(4, 1fr); gap: 16px; margin-bottom: 18px; }
  .kpi { padding: 18px 20px; position: relative; overflow: hidden; }
  .kpi::before { content: ""; position: absolute; left: 0; top: 0; bottom: 0; width: 4px; background: var(--c, var(--brand)); }
  .kl { font-size: 13px; color: var(--ink2); font-weight: 500; }
  .kv { font-size: 30px; font-weight: 700; letter-spacing: -0.02em; margin-top: 4px; font-variant-numeric: tabular-nums; }
  .kn { font-size: 12px; color: var(--muted); margin-top: 2px; }

  /* Dashboard panels */
  .panels { display: grid; grid-template-columns: 1.3fr 1fr; gap: 16px; }
  .panel { padding: 20px 22px; }
  .ph { display: flex; justify-content: space-between; align-items: center; margin-bottom: 16px; }
  .ph h3 { margin: 0; font-size: 15px; font-weight: 650; }
  .stack { display: flex; height: 14px; border-radius: 99px; overflow: hidden; background: var(--line); gap: 2px; }
  .seg { height: 100%; transition: flex 0.4s ease; }
  .legend { display: grid; grid-template-columns: 1fr 1fr; gap: 10px 16px; margin-top: 16px; }
  .legend-item { display: flex; align-items: center; gap: 8px; color: var(--ink2); }
  .legend-item b { margin-left: auto; color: var(--ink); font-variant-numeric: tabular-nums; }
  .dot { width: 9px; height: 9px; border-radius: 50%; flex: none; }
  .health { display: grid; grid-template-columns: 1fr 1fr; gap: 12px; margin-top: 22px; padding-top: 18px; border-top: 1px solid var(--line); }
  .health div { background: var(--hover); border-radius: 10px; padding: 12px 14px; }
  .health .k { font-size: 12px; color: var(--ink2); }
  .health .v { font-size: 18px; font-weight: 700; margin-top: 2px; font-variant-numeric: tabular-nums; }

  .queue { list-style: none; margin: 0; padding: 0; }
  .queue li { display: flex; justify-content: space-between; align-items: center; gap: 12px; padding: 12px 0; border-top: 1px solid var(--line); }
  .queue li:first-child { border-top: 0; padding-top: 0; }
  .queue b { display: block; font-weight: 650; }
  .queue span { font-size: 12px; color: var(--ink2); }
  .empty-line { color: var(--ink2); font-size: 13px; }

  /* Status colors */
  .ok { color: var(--ok); background: var(--ok-s); }
  .info { color: var(--info); background: var(--info-s); }
  .warn { color: var(--warn); background: var(--warn-s); }
  .bad { color: var(--bad); background: var(--bad-s); }
  .stack .seg.ok { background: var(--ok); }
  .stack .seg.info { background: var(--info); }
  .stack .seg.warn { background: #d97706; }
  .stack .seg.bad { background: var(--bad); }
  .dot.ok { background: var(--ok); }
  .dot.info { background: var(--info); }
  .dot.warn { background: #d97706; }
  .dot.bad { background: var(--bad); }

  .pill { display: inline-flex; align-items: center; gap: 7px; padding: 4px 10px; border-radius: 999px; font-size: 12px; font-weight: 600; white-space: nowrap; }
  .pill i { width: 6px; height: 6px; border-radius: 50%; background: currentColor; }
  .chip { display: inline-block; padding: 3px 8px; border-radius: 6px; font-size: 12px; font-weight: 600; white-space: nowrap; }

  /* Vehicles toolbar and table */
  .toolbar { display: flex; gap: 10px; flex-wrap: wrap; margin-bottom: 16px; }
  .input, .select {
    height: 38px; border: 1px solid var(--line); border-radius: 9px; background: var(--card);
    padding: 0 12px; outline: none;
  }
  .input:focus, .select:focus { border-color: var(--brand); box-shadow: 0 0 0 3px var(--brand-s); }
  .input.grow { flex: 1; min-width: 220px; }
  .select { cursor: pointer; }

  .table-wrap { overflow-x: auto; }
  table { width: 100%; border-collapse: collapse; min-width: 900px; }
  th {
    text-align: left; font-size: 12px; font-weight: 600; color: var(--ink2); background: var(--hover);
    padding: 12px 16px; text-transform: uppercase; letter-spacing: 0.04em; white-space: nowrap;
    border-bottom: 1px solid var(--line);
  }
  td { padding: 14px 16px; border-top: 1px solid var(--line); vertical-align: middle; }
  tbody tr:hover { background: var(--hover); }
  tbody tr:first-child td { border-top: 0; }
  .num { font-variant-numeric: tabular-nums; white-space: nowrap; }
  .muted { color: var(--muted); }
  .small { font-size: 12px; }
  .veh { display: flex; align-items: center; gap: 12px; }
  .thumb {
    width: 38px; height: 38px; border-radius: 10px; display: grid; place-items: center; flex: none;
    color: #fff; font-weight: 700; font-size: 14px;
  }
  .plate { font-weight: 650; letter-spacing: 0.02em; font-variant-numeric: tabular-nums; }
  .fuel { display: flex; align-items: center; gap: 8px; min-width: 120px; }
  .fuel-track { flex: 1; height: 6px; background: var(--line); border-radius: 99px; overflow: hidden; }
  .fuel-track span { display: block; height: 100%; background: var(--ok); border-radius: 99px; }
  .fuel.mid .fuel-track span { background: #d97706; }
  .fuel.low .fuel-track span { background: var(--bad); }
  .fuel b { font-size: 12px; min-width: 36px; font-variant-numeric: tabular-nums; }
  .actions { white-space: nowrap; text-align: right; }
  .empty { text-align: center; padding: 56px 20px; color: var(--ink2); }
  .count { font-size: 13px; color: var(--ink2); margin-top: 12px; }

  /* Dialogs */
  dialog { border: 0; border-radius: 16px; background: var(--card); color: var(--ink); padding: 0; width: min(560px, calc(100vw - 32px)); box-shadow: 0 30px 80px rgba(15,23,42,0.3); }
  dialog::backdrop { background: rgba(15,23,42,0.5); }
  .dlg { padding: 26px; }
  .dlg h2 { margin: 0 0 4px; font-size: 18px; font-weight: 700; }
  .lede { color: var(--ink2); margin: 0 0 20px; font-size: 13px; }
  .form-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 14px 16px; }
  .field { display: flex; flex-direction: column; gap: 6px; }
  .field.full { grid-column: 1 / -1; }
  .field label { font-size: 12px; font-weight: 600; color: var(--ink2); }
  .field input, .field select {
    height: 40px; border: 1px solid var(--line); border-radius: 9px; background: var(--card);
    padding: 0 12px; outline: none; width: 100%;
  }
  .field input:focus, .field select:focus { border-color: var(--brand); box-shadow: 0 0 0 3px var(--brand-s); }
  .error { color: var(--bad); background: var(--bad-s); padding: 10px 12px; border-radius: 9px; font-size: 13px; margin: 16px 0 0; }
  .dlg-foot { display: flex; justify-content: flex-end; gap: 10px; margin-top: 22px; }

  .toast {
    position: fixed; left: 50%; bottom: 26px; transform: translate(-50%, 140px);
    background: var(--ink); color: #fff; padding: 11px 18px; border-radius: 10px;
    font-size: 14px; transition: transform 0.3s ease; box-shadow: 0 12px 30px rgba(0,0,0,0.2);
  }
  .toast.show { transform: translate(-50%, 0); }

  @media (max-width: 1100px) {
    .kpis { grid-template-columns: repeat(2, 1fr); }
    .panels { grid-template-columns: 1fr; }
    .hide-md { display: none; }
  }
  @media (max-width: 760px) {
    body { flex-direction: column; }
    .side { width: 100%; height: auto; position: static; flex-direction: row; align-items: center; padding: 14px 16px; gap: 14px; }
    .side-foot { display: none; }
    .nav { flex-direction: row; }
    .main { padding: 20px 16px 48px; }
    h1 { font-size: 21px; }
    .form-grid { grid-template-columns: 1fr; }
  }
</style>
</head>
<body>

<aside class="side">
  <div class="brand">
    <div class="logo">SF</div>
    <div><div class="bn">SmartFleet</div><div class="bs">Vehicle management</div></div>
  </div>
  <nav class="nav">
    <button class="nav-btn" data-view="dashboard" aria-current="true">Dashboard</button>
    <button class="nav-btn" data-view="vehicles" aria-current="false">Vehicles</button>
  </nav>
  <div class="side-foot">Demo data lives in server memory and resets when the app restarts.</div>
</aside>

<main class="main">
  <header class="topbar">
    <div>
      <h1 id="page-title">Dashboard</h1>
      <p class="sub" id="page-sub">Fleet status at a glance</p>
    </div>
    <button id="add-btn" class="btn primary" type="button">+ Add vehicle</button>
  </header>

  <section id="view-dashboard">
    <div class="kpis">
      <div class="card kpi" style="--c:#2563eb"><div class="kl">Total fleet</div><div class="kv" id="k-total">0</div><div class="kn" id="k-total-n">&nbsp;</div></div>
      <div class="card kpi" style="--c:#15803d"><div class="kl">Available now</div><div class="kv" id="k-avail">0</div><div class="kn" id="k-avail-n">&nbsp;</div></div>
      <div class="card kpi" style="--c:#0ea5e9"><div class="kl">On the road</div><div class="kv" id="k-use">0</div><div class="kn" id="k-use-n">&nbsp;</div></div>
      <div class="card kpi" style="--c:#d97706"><div class="kl">Service due</div><div class="kv" id="k-due">0</div><div class="kn">Within the next 30 days</div></div>
    </div>

    <div class="panels">
      <div class="card panel">
        <div class="ph"><h3>Fleet status</h3></div>
        <div class="stack" id="breakdown"></div>
        <div class="legend" id="legend"></div>
        <div class="health" id="health"></div>
      </div>
      <div class="card panel">
        <div class="ph">
          <h3>Service queue</h3>
          <button class="btn ghost sm" data-view="vehicles" type="button">View all</button>
        </div>
        <ul class="queue" id="queue"></ul>
      </div>
    </div>
  </section>

  <section id="view-vehicles" hidden>
    <div class="toolbar">
      <input id="search" class="input grow" type="search" placeholder="Search plate, make, model or driver">
      <select id="status-filter" class="select" aria-label="Filter by status">
        <option value="">All statuses</option>
        <option value="AVAILABLE">Available</option>
        <option value="IN_USE">In use</option>
        <option value="MAINTENANCE">Maintenance</option>
        <option value="OUT_OF_SERVICE">Out of service</option>
      </select>
      <select id="type-filter" class="select" aria-label="Filter by type">
        <option value="">All types</option>
      </select>
      <select id="sort" class="select" aria-label="Sort by">
        <option value="plate">Sort: Plate</option>
        <option value="make">Sort: Make</option>
        <option value="status">Sort: Status</option>
        <option value="mileage">Sort: Odometer</option>
        <option value="fuel">Sort: Fuel</option>
        <option value="service">Sort: Next service</option>
      </select>
      <button id="dir" class="btn sm" type="button" aria-label="Toggle sort direction">Asc</button>
    </div>

    <div class="card table-wrap">
      <table>
        <thead>
          <tr>
            <th>Vehicle</th>
            <th class="hide-md">Type</th>
            <th>Status</th>
            <th>Odometer</th>
            <th>Fuel</th>
            <th>Next service</th>
            <th class="hide-md">Driver</th>
            <th></th>
          </tr>
        </thead>
        <tbody id="rows"></tbody>
      </table>
    </div>
    <div class="count" id="count"></div>
  </section>
</main>

<dialog id="vehicle-dialog">
  <form id="vehicle-form" class="dlg">
    <h2 id="dialog-title">Add vehicle</h2>
    <p class="lede" id="dialog-sub"></p>
    <div class="form-grid">
      <div class="field full">
        <label for="f-plate">Registration plate</label>
        <input id="f-plate" maxlength="15" placeholder="KA01AB1234" required>
      </div>
      <div class="field">
        <label for="f-make">Make</label>
        <input id="f-make" maxlength="40" required>
      </div>
      <div class="field">
        <label for="f-model">Model</label>
        <input id="f-model" maxlength="40" required>
      </div>
      <div class="field">
        <label for="f-year">Year</label>
        <input id="f-year" type="number" min="1980" max="2100" required>
      </div>
      <div class="field">
        <label for="f-type">Type</label>
        <select id="f-type" required></select>
      </div>
      <div class="field">
        <label for="f-status">Status</label>
        <select id="f-status" required></select>
      </div>
      <div class="field">
        <label for="f-mileage">Odometer (km)</label>
        <input id="f-mileage" type="number" min="0" required>
      </div>
      <div class="field">
        <label for="f-fuel">Fuel (%)</label>
        <input id="f-fuel" type="number" min="0" max="100" required>
      </div>
      <div class="field">
        <label for="f-driver">Assigned driver</label>
        <input id="f-driver" maxlength="60" placeholder="Optional">
      </div>
      <div class="field">
        <label for="f-next">Next service date</label>
        <input id="f-next" type="date" required>
      </div>
    </div>
    <p id="form-error" class="error" hidden></p>
    <div class="dlg-foot">
      <button type="button" class="btn ghost" data-close>Cancel</button>
      <button type="submit" class="btn primary">Save vehicle</button>
    </div>
  </form>
</dialog>

<dialog id="confirm-dialog">
  <div class="dlg">
    <h2>Remove vehicle?</h2>
    <p id="confirm-text" class="lede"></p>
    <div class="dlg-foot">
      <button type="button" class="btn ghost" data-close>Keep</button>
      <button type="button" id="confirm-delete" class="btn primary" style="background:#b91c1c;border-color:#b91c1c">Remove</button>
    </div>
  </div>
</dialog>

<div id="toast" class="toast" role="status"></div>

<script>
(() => {
  'use strict';

  const API = '/api';
  const STATUS = {
    AVAILABLE: { label: 'Available', cls: 'ok' },
    IN_USE: { label: 'In use', cls: 'info' },
    MAINTENANCE: { label: 'Maintenance', cls: 'warn' },
    OUT_OF_SERVICE: { label: 'Out of service', cls: 'bad' },
  };
  const TITLES = {
    dashboard: ['Dashboard', 'Fleet status at a glance'],
    vehicles: ['Vehicles', 'Every registered vehicle, filterable and sortable'],
  };

  const state = {
    view: 'dashboard', types: [], stats: null, vehicles: [],
    filters: { search: '', status: '', type: '', sort: 'plate', dir: 'asc' },
    editingId: null, deleteId: null,
  };

  const $ = (sel) => document.querySelector(sel);
  const $$ = (sel) => document.querySelectorAll(sel);

  /* ---------- Helpers ---------- */

  function esc(value) {
    return String(value).replace(/[&<>"']/g, (c) => ({
      '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;',
    }[c]));
  }

  function fmtNum(n) {
    return Number(n).toLocaleString('en-IN');
  }

  function pct(part, total) {
    return total ? Math.round((part / total) * 100) : 0;
  }

  function hue(id) {
    return `hsl(${(id * 67) % 360} 55% 45%)`;
  }

  function fmtDate(iso) {
    return new Date(iso + 'T00:00:00').toLocaleDateString('en-IN', { day: '2-digit', month: 'short', year: 'numeric' });
  }

  function daysUntil(iso) {
    const today = new Date();
    today.setHours(0, 0, 0, 0);
    return Math.round((new Date(iso + 'T00:00:00') - today) / 86400000);
  }

  function isoDate(d) {
    const pad = (n) => String(n).padStart(2, '0');
    return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
  }

  function addDays(n) {
    const d = new Date();
    d.setDate(d.getDate() + n);
    return isoDate(d);
  }

  function serviceBadge(iso) {
    const d = daysUntil(iso);
    if (d < 0) return `<span class="chip bad">Overdue ${-d}d</span>`;
    if (d === 0) return `<span class="chip warn">Due today</span>`;
    if (d <= 7) return `<span class="chip warn">Due in ${d}d</span>`;
    return `<span class="muted">${fmtDate(iso)}</span>`;
  }

  function statusPill(key) {
    const s = STATUS[key] || { label: key, cls: '' };
    return `<span class="pill ${s.cls}"><i></i>${esc(s.label)}</span>`;
  }

  function fuelBar(f) {
    const cls = f < 20 ? 'low' : f < 40 ? 'mid' : '';
    return `<div class="fuel ${cls}"><div class="fuel-track"><span style="width:${f}%"></span></div><b>${f}%</b></div>`;
  }

  function toast(message) {
    const el = $('#toast');
    el.textContent = message;
    el.classList.add('show');
    clearTimeout(toast.timer);
    toast.timer = setTimeout(() => el.classList.remove('show'), 2600);
  }

  const fail = (err) => toast(err.message);

  function debounce(fn, ms) {
    let timer;
    return (...args) => {
      clearTimeout(timer);
      timer = setTimeout(() => fn(...args), ms);
    };
  }

  async function request(path, options = {}) {
    const res = await fetch(API + path, {
      headers: { 'Content-Type': 'application/json' },
      ...options,
    });
    if (res.status === 204) return null;
    const data = await res.json().catch(() => ({}));
    if (!res.ok) throw new Error(data.error || `Request failed (${res.status})`);
    return data;
  }

  /* ---------- Views ---------- */

  function show(view) {
    state.view = view;
    $('#view-dashboard').hidden = view !== 'dashboard';
    $('#view-vehicles').hidden = view !== 'vehicles';
    $('#page-title').textContent = TITLES[view][0];
    $('#page-sub').textContent = TITLES[view][1];
    $$('.nav-btn').forEach((b) => b.setAttribute('aria-current', String(b.dataset.view === view)));
    if (view === 'vehicles') loadVehicles().catch(fail);
  }

  /* ---------- Data loading ---------- */

  async function loadTypes() {
    state.types = await request('/types');
    $('#f-type').innerHTML = state.types.map((t) => `<option>${esc(t)}</option>`).join('');
    $('#type-filter').insertAdjacentHTML('beforeend',
      state.types.map((t) => `<option value="${esc(t)}">${esc(t)}</option>`).join(''));
    $('#f-status').innerHTML = Object.entries(STATUS)
      .map(([k, s]) => `<option value="${k}">${esc(s.label)}</option>`).join('');
  }

  async function loadVehicles() {
    const params = new URLSearchParams(state.filters);
    state.vehicles = await request(`/vehicles?${params}`);
    renderVehicles();
  }

  async function loadStats() {
    state.stats = await request('/stats');
    renderDashboard();
  }

  async function loadAll() {
    await Promise.all([loadStats(), loadVehicles()]);
  }

  /* ---------- Dashboard rendering ---------- */

  function renderDashboard() {
    const s = state.stats;
    if (!s) return;

    $('#k-total').textContent = s.total;
    $('#k-total-n').textContent = `${s.maintenance + s.outOfService} off the road`;
    $('#k-avail').textContent = s.available;
    $('#k-avail-n').textContent = `${pct(s.available, s.total)}% of fleet ready`;
    $('#k-use').textContent = s.inUse;
    $('#k-use-n').textContent = `${pct(s.inUse, s.total)}% currently assigned`;
    $('#k-due').textContent = s.dueSoon;

    const segments = [
      ['AVAILABLE', s.available], ['IN_USE', s.inUse],
      ['MAINTENANCE', s.maintenance], ['OUT_OF_SERVICE', s.outOfService],
    ];
    $('#breakdown').innerHTML = segments
      .map(([k, v]) => `<span class="seg ${STATUS[k].cls}" style="flex:${v}" title="${STATUS[k].label}: ${v}"></span>`)
      .join('');
    $('#legend').innerHTML = segments
      .map(([k, v]) => `<div class="legend-item"><span class="dot ${STATUS[k].cls}"></span>${esc(STATUS[k].label)}<b>${v}</b></div>`)
      .join('');

    $('#health').innerHTML = [
      ['Average fuel', `${s.avgFuel}%`],
      ['Total odometer', `${fmtNum(s.totalMileage)} km`],
      ['In workshop', s.maintenance],
      ['Out of service', s.outOfService],
    ].map(([k, v]) => `<div><div class="k">${esc(k)}</div><div class="v">${esc(v)}</div></div>`).join('');

    $('#queue').innerHTML = s.serviceQueue.length
      ? s.serviceQueue.slice(0, 6).map((v) => `
          <li>
            <div><b>${esc(v.plate)}</b><span>${esc(v.make)} ${esc(v.model)} · ${v.driver ? esc(v.driver) : 'Unassigned'}</span></div>
            ${serviceBadge(v.nextService)}
          </li>`).join('')
      : '<li class="empty-line">No services due in the next 30 days.</li>';
  }

  function renderVehicles() {
    const list = state.vehicles;
    const body = $('#rows');

    body.innerHTML = list.length
      ? list.map((v) => `
        <tr>
          <td>
            <div class="veh">
              <div class="thumb" style="background:${hue(v.id)}">${esc(v.make.charAt(0))}</div>
              <div>
                <div class="plate">${esc(v.plate)}</div>
                <div class="muted small">${esc(v.make)} ${esc(v.model)} · ${v.year}</div>
              </div>
            </div>
          </td>
          <td class="hide-md">${esc(v.type)}</td>
          <td>${statusPill(v.status)}</td>
          <td class="num">${fmtNum(v.mileage)} km</td>
          <td>${fuelBar(v.fuel)}</td>
          <td class="num">${serviceBadge(v.nextService)}</td>
          <td class="hide-md">${v.driver ? esc(v.driver) : '<span class="muted">Unassigned</span>'}</td>
          <td class="actions">
            <button class="btn ghost sm" data-action="edit" data-id="${v.id}" type="button">Edit</button>
            <button class="btn ghost sm danger-ghost" data-action="delete" data-id="${v.id}" type="button">Delete</button>
          </td>
        </tr>`).join('')
      : `<tr><td colspan="8" class="empty">No vehicles match these filters.</td></tr>`;

    $('#count').textContent = `${list.length} vehicle${list.length === 1 ? '' : 's'}`;
    $('#dir').textContent = state.filters.dir === 'asc' ? 'Asc' : 'Desc';
    $('#sort').value = state.filters.sort;
  }

  /* ---------- Add / Edit ---------- */

  function openForm(v = null) {
    state.editingId = v ? v.id : null;
    $('#vehicle-form').reset();
    $('#form-error').hidden = true;
    $('#dialog-title').textContent = v ? 'Edit vehicle' : 'Add vehicle';
    $('#dialog-sub').textContent = v
      ? `Update the details for ${v.plate}.`
      : 'Register a new vehicle in the fleet.';

    if (v) {
      $('#f-plate').value = v.plate;
      $('#f-make').value = v.make;
      $('#f-model').value = v.model;
      $('#f-year').value = v.year;
      $('#f-type').value = v.type;
      $('#f-status').value = v.status;
      $('#f-mileage').value = v.mileage;
      $('#f-fuel').value = v.fuel;
      $('#f-driver').value = v.driver;
      $('#f-next').value = v.nextService;
    } else {
      $('#f-year').value = new Date().getFullYear();
      $('#f-status').value = 'AVAILABLE';
      $('#f-fuel').value = 100;
      $('#f-mileage').value = 0;
      $('#f-next').value = addDays(90);
    }
    $('#vehicle-dialog').showModal();
    $('#f-plate').focus();
  }

  $('#vehicle-form').addEventListener('submit', async (e) => {
    e.preventDefault();
    const body = JSON.stringify({
      plate: $('#f-plate').value.trim(),
      make: $('#f-make').value.trim(),
      model: $('#f-model').value.trim(),
      year: Number($('#f-year').value),
      type: $('#f-type').value,
      status: $('#f-status').value,
      mileage: Number($('#f-mileage').value),
      fuel: Number($('#f-fuel').value),
      driver: $('#f-driver').value.trim(),
      nextService: $('#f-next').value,
    });

    const errorBox = $('#form-error');
    errorBox.hidden = true;
    const editing = state.editingId !== null;

    try {
      if (editing) {
        await request(`/vehicles/${state.editingId}`, { method: 'PUT', body });
      } else {
        await request('/vehicles', { method: 'POST', body });
      }
      $('#vehicle-dialog').close();
      toast(editing ? 'Vehicle updated' : 'Vehicle added to fleet');
      await loadAll();
    } catch (err) {
      errorBox.textContent = err.message;
      errorBox.hidden = false;
    }
  });

  /* ---------- Delete ---------- */

  $('#confirm-delete').addEventListener('click', async () => {
    try {
      await request(`/vehicles/${state.deleteId}`, { method: 'DELETE' });
      $('#confirm-dialog').close();
      toast('Vehicle removed');
      await loadAll();
    } catch (err) {
      fail(err);
    }
  });

  /* ---------- Events ---------- */

  $('#rows').addEventListener('click', (e) => {
    const btn = e.target.closest('button[data-action]');
    if (!btn) return;
    const id = Number(btn.dataset.id);
    const v = state.vehicles.find((x) => x.id === id);
    if (!v) return;

    if (btn.dataset.action === 'edit') {
      openForm(v);
    } else {
      state.deleteId = id;
      $('#confirm-text').textContent = `${v.plate} (${v.make} ${v.model}) will be removed from the fleet.`;
      $('#confirm-dialog').showModal();
    }
  });

  $$('[data-view]').forEach((el) => {
    el.addEventListener('click', () => show(el.dataset.view));
  });

  $('#search').addEventListener('input', debounce((e) => {
    state.filters.search = e.target.value.trim();
    loadVehicles().catch(fail);
  }, 250));

  $('#status-filter').addEventListener('change', (e) => {
    state.filters.status = e.target.value;
    loadVehicles().catch(fail);
  });

  $('#type-filter').addEventListener('change', (e) => {
    state.filters.type = e.target.value;
    loadVehicles().catch(fail);
  });

  $('#sort').addEventListener('change', (e) => {
    state.filters.sort = e.target.value;
    loadVehicles().catch(fail);
  });

  $('#dir').addEventListener('click', () => {
    state.filters.dir = state.filters.dir === 'asc' ? 'desc' : 'asc';
    loadVehicles().catch(fail);
  });

  $('#add-btn').addEventListener('click', () => openForm());

  document.querySelectorAll('[data-close]').forEach((btn) => {
    btn.addEventListener('click', () => btn.closest('dialog').close());
  });

  /* ---------- Start ---------- */

  show('dashboard');
  loadTypes()
    .then(loadAll)
    .catch(fail);
})();
</script>
</body>
</html>
""";
}