package jalanjalan;

import org.cloudbus.cloudsim.*;
import org.cloudbus.cloudsim.VmSchedulerTimeShared;

import java.util.*;

/**
 * DVFS controller + VmScheduler (host-level) yang menskalakan alokasi MIPS ke VM
 * berdasarkan utilisasi host saat ini. Ini MENGUBAH laju eksekusi cloudlet,
 * sehingga makespan/throughput berbeda dari round-robin murni.
 */
public class DVFS {

    /** Level DVFS dengan rasio frekuensi 0..1 */
    public static final class Level {
        public final String name;
        public final double fRatio;
        public Level(String name, double fRatio) { this.name = name; this.fRatio = fRatio; }
        @Override public String toString(){ return name + "(" + fRatio + ")"; }
    }

    /** Hasil estimasi energi per host dan total. */
    public static final class Result {
        public final double totalEnergyKWh;
        public final Map<Integer, Double> energyPerHostKWh;
        public final Map<Integer, Level>  levelPerHostByAvgUtil;
        public Result(double total, Map<Integer, Double> perHost, Map<Integer, Level> lvlMap) {
            this.totalEnergyKWh = total; this.energyPerHostKWh = perHost; this.levelPerHostByAvgUtil = lvlMap;
        }
    }

    private final double pMax;            // W
    private final double idleRatio;       // 0..1
    private final int vmsPerHost;
    private final List<Level> levels;

    public DVFS(double pMaxWatts, double idlePowerRatio, int vmsPerHost) {
        this.pMax = pMaxWatts;
        this.idleRatio = idlePowerRatio;
        this.vmsPerHost = vmsPerHost;
        this.levels = defaultLevels();
    }

    private static List<Level> defaultLevels() {
        List<Level> lvls = new ArrayList<>();
        lvls.add(new Level("L1-50%", 0.50));
        lvls.add(new Level("L2-70%", 0.70));
        lvls.add(new Level("L3-85%", 0.85));
        lvls.add(new Level("L4-100%", 1.00));
        return lvls;
    }

    /** Heuristik: pilih level dari utilisasi (0..1). */
    public Level pickLevel(double u01) {
        double u = Math.max(0.0, Math.min(1.0, u01));
        if (u <= 0.30) return levels.get(0);
        if (u <= 0.60) return levels.get(1);
        if (u <= 0.85) return levels.get(2);
        return levels.get(3);
    }

    /**
     * Estimasi energi (pasca-simulasi) berbasis busy time & makespan.
     * Dinamis: komponen daya ~ s^3 (CMOS dynamic power).
     */
    public Result estimateEnergy(Map<Integer, Double> hostBusySeconds, double makespanSeconds) {
        Map<Integer, Double> energyPerHost = new HashMap<>();
        Map<Integer, Level>  lvlByAvgUtil  = new HashMap<>();

        double pIdle   = idleRatio * pMax;
        double pDynMax = pMax - pIdle;
        double hours   = makespanSeconds / 3600.0;
        double total   = 0.0;

        for (Map.Entry<Integer, Double> e : hostBusySeconds.entrySet()) {
            int hostId = e.getKey();
            double busy = Math.max(0.0, e.getValue());
            double u = 0.0;
            if (makespanSeconds > 0 && vmsPerHost > 0) {
                u = Math.min(1.0, busy / (makespanSeconds * vmsPerHost));
            }
            Level lvl = pickLevel(u);
            double s  = lvl.fRatio;

            double pAvg = pIdle + (pDynMax * Math.pow(s, 3)) * u; // W
            double eKWh = (pAvg * hours) / 1000.0;
            energyPerHost.put(hostId, eKWh);
            lvlByAvgUtil.put(hostId, lvl);
            total += eKWh;
        }
        return new Result(total, energyPerHost, lvlByAvgUtil);
    }

    /**
     * VmScheduler host-level yang menerapkan DVFS dengan menskalakan MIPS permintaan VM.
     * Override allocatePesForVm: hitung utilisasi host saat ini → pilih level → skala mipsShare.
     */
    public static class DvfsVmSchedulerTimeShared extends VmSchedulerTimeShared {

        private final DVFS controller;

        public DvfsVmSchedulerTimeShared(List<? extends Pe> pelist, DVFS controller) {
            super(pelist);
            this.controller = controller;
        }

        @Override
        public boolean allocatePesForVm(Vm vm, List<Double> mipsShareRequested) {
            if (mipsShareRequested == null || mipsShareRequested.isEmpty()) {
                return super.allocatePesForVm(vm, mipsShareRequested);
            }

            // Kapasitas host (MIPS) = kapasitas tiap PE * jumlah PE
            double peCapacity = getPeCapacity();      // MIPS per PE
            int    numPe      = getPeList().size();   // jumlah PE di host
            double hostCapacity = peCapacity * numPe;

            // Total MIPS yang saat ini sudah dialokasikan ke VM-VM lain di host ini
            double currentAllocated = 0.0;
            for (List<Double> alloc : getMipsMap().values()) {
                for (Double d : alloc) currentAllocated += (d == null ? 0.0 : d.doubleValue());
            }

            // Permintaan VM ini
            double reqThis = 0.0;
            for (Double d : mipsShareRequested) reqThis += (d == null ? 0.0 : d.doubleValue());

            // Perkiraan utilisasi host bila permintaan ini dipenuhi
            double util = 0.0;
            if (hostCapacity > 0) util = Math.min(1.0, (currentAllocated + reqThis) / hostCapacity);

            // Pilih level DVFS → faktor skala s
            double s = 1.0;
            if (controller != null) s = controller.pickLevel(util).fRatio;

            // Skala permintaan MIPS sesuai s (frekuensi lebih rendah ⇒ kapasitas efektif lebih kecil)
            List<Double> scaled = new ArrayList<>(mipsShareRequested.size());
            for (Double m : mipsShareRequested) {
                double val = (m == null ? 0.0 : m.doubleValue()) * s;
                if (val < 0) val = 0;
                scaled.add(val);
            }

            return super.allocatePesForVm(vm, scaled);
        }
    }
}
