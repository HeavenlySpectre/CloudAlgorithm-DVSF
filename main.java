package jalanjalan;

import org.cloudbus.cloudsim.*;
import org.cloudbus.cloudsim.core.CloudSim;
import org.cloudbus.cloudsim.provisioners.*;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.*;

public class main {

    // ===== Dataset =====
    static final String DATASET_PATH =
    	// Cek File path dataset 
        "D:\\Programming\\SOKA\\cloudsim-4.0\\cloudsim-4.0\\datasets\\SDSC\\SDSCDataset.txt"; 

    // Topologi 
    static final int NUM_DATACENTERS = 6;
    static final int HOSTS_PER_DC    = 3;
    static final int VMS_PER_HOST    = 3;

    // Host spec
    static final int  HOST_RAM_MB       = 6144;
    static final long HOST_STORAGE_MB   = 1_000_000L;
    static final int  HOST_BW           = 10_000;
    static final int  HOST_PES          = 1;
    static final int  HOST_PE_MIPS      = 6000;

    // Biaya DC
    static final double DC_COST_PER_SEC     = 3.0;
    static final double DC_COST_PER_MEM     = 0.05;
    static final double DC_COST_PER_STORAGE = 0.1;
    static final double DC_COST_PER_BW      = 0.1;

    // VM spec
    static final int    VM_PES        = 1;
    static final int    VM_MIPS       = 1000;
    static final int    VM_RAM_MB     = 512;
    static final long   VM_STORAGE_MB = 10_000L;
    static final long   VM_BW         = 1000L;

    // Cloudlet spec
    static final int    CLOUDLET_PES         = 1;
    static final long   CLOUDLET_FILE_SIZE   = 300L;
    static final long   CLOUDLET_OUTPUT_SIZE = 300L;

    // DVFS/Energi
    static final double POWER_PER_HOST_WATT = 200.0; // W (Pmax)
    static final double IDLE_POWER_RATIO    = 0.60;  // Pidle = 60% Pmax

    private static int HOST_ID_SEQ = 0;

    public static void main(String[] args) {
        System.out.println("FOR THE EMPEROR!");

        try {
            List<Long> lengths = loadCloudletLengths(DATASET_PATH);
            if (lengths.isEmpty()) throw new RuntimeException("Dataset kosong/gagal dibaca: " + DATASET_PATH);
            System.out.println("Dataset loaded: " + lengths.size() + " cloudlet length(s)");

            CloudSim.init(1, Calendar.getInstance(), false);

            // Controller DVFS (dibutuhkan saat buat Host & estimasi energi)
            DVFS dvfs = new DVFS(POWER_PER_HOST_WATT, IDLE_POWER_RATIO, VMS_PER_HOST);

            // Datacenter
            List<Datacenter> dcs = new ArrayList<>();
            for (int i = 0; i < NUM_DATACENTERS; i++) dcs.add(createDatacenter("Datacenter_" + i, dvfs));

            DatacenterBroker broker = createBroker();
            int brokerId = broker.getId();

            // VM (CloudletScheduler tetap TimeShared)
            int totalVMs = NUM_DATACENTERS * HOSTS_PER_DC * VMS_PER_HOST;
            List<Vm> vmList = createVmList(brokerId, totalVMs);
            broker.submitVmList(vmList);

            // Cloudlet (Round-Robin assignment)
            List<Cloudlet> clList = createCloudletsFromLengths(brokerId, vmList, lengths);
            broker.submitCloudletList(clList);

            // Run
            CloudSim.startSimulation();
            List<Cloudlet> finished = broker.getCloudletReceivedList();
            CloudSim.stopSimulation();

            // Output (termasuk energi DVFS)
            printAggregateMetrics(finished, totalVMs, vmList, dvfs);

            System.out.println("Selesai ✔️");
        } catch (Exception e) {
            System.out.println("Terjadi pada Error Simulasi");
            e.printStackTrace();
        }
    }

    // ---------- Infra builders ----------

    private static Datacenter createDatacenter(String name, DVFS dvfs) {
        List<Host> hostList = new ArrayList<>();

        for (int h = 0; h < HOSTS_PER_DC; h++) {
            List<Pe> peList = new ArrayList<>();
            for (int p = 0; p < HOST_PES; p++) {
                peList.add(new Pe(p, new PeProvisionerSimple(HOST_PE_MIPS)));
            }

            // DVFS aktif di HOST (VmScheduler)
            Host host = new Host(
                HOST_ID_SEQ++,
                new RamProvisionerSimple(HOST_RAM_MB),
                new BwProvisionerSimple(HOST_BW),
                HOST_STORAGE_MB,
                peList,
                new DVFS.DvfsVmSchedulerTimeShared(peList, dvfs)
            );
            hostList.add(host);
        }

        DatacenterCharacteristics ch = new DatacenterCharacteristics(
                "x86", "Linux", "Xen", hostList, 7.0,
                DC_COST_PER_SEC, DC_COST_PER_MEM, DC_COST_PER_STORAGE, DC_COST_PER_BW
        );

        try {
            return new Datacenter(name, ch, new VmAllocationPolicySimple(hostList), new LinkedList<Storage>(), 0);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static DatacenterBroker createBroker() {
        try { return new DatacenterBroker("Broker"); }
        catch (Exception e) { throw new RuntimeException(e); }
    }

    private static List<Vm> createVmList(int brokerId, int totalVMs) {
        List<Vm> vmList = new ArrayList<>(totalVMs);
        for (int i = 0; i < totalVMs; i++) {
            Vm vm = new Vm(
                i, brokerId, VM_MIPS, VM_PES, VM_RAM_MB, VM_BW, VM_STORAGE_MB,
                "Xen", new CloudletSchedulerTimeShared()
            );
            vmList.add(vm);
        }
        return vmList;
    }

    private static List<Cloudlet> createCloudletsFromLengths(int brokerId, List<Vm> vmList, List<Long> lengths) {
        List<Cloudlet> list = new ArrayList<>(lengths.size());
        UtilizationModel util = new UtilizationModelFull();
        for (int i = 0; i < lengths.size(); i++) {
            Cloudlet c = new Cloudlet(i, lengths.get(i), CLOUDLET_PES, CLOUDLET_FILE_SIZE, CLOUDLET_OUTPUT_SIZE, util, util, util);
            c.setUserId(brokerId);
            c.setVmId(vmList.get(i % vmList.size()).getId()); // Round-Robin
            list.add(c);
        }
        return list;
    }

    // ---------- Metrics & Energy ----------

    private static void printAggregateMetrics(List<Cloudlet> list, int totalVMs, List<Vm> vmList, DVFS dvfs) {
        int completed = 0;
        double totalCpuTime = 0, totalWaitTime = 0, sumStart = 0, sumExec = 0, sumFinish = 0;
        double minStart = Double.POSITIVE_INFINITY, maxFinish = 0;

        Map<Integer, Double> vmBusy = new HashMap<>();

        for (Cloudlet c : list) {
            if (c.getStatus() != Cloudlet.SUCCESS) continue;
            completed++;
            double exec = c.getActualCPUTime();
            double start = c.getExecStartTime();
            double finish = c.getFinishTime();
            double wait = c.getWaitingTime();

            totalCpuTime += exec;
            totalWaitTime += wait;
            sumStart += start; sumExec += exec; sumFinish += finish;
            if (start < minStart) minStart = start;
            if (finish > maxFinish) maxFinish = finish;

            vmBusy.merge(c.getVmId(), exec, Double::sum);
        }

        double avgStart  = completed > 0 ? sumStart  / completed : 0.0;
        double avgExec   = completed > 0 ? sumExec   / completed : 0.0;
        double avgFinish = completed > 0 ? sumFinish / completed : 0.0;

        double makespan   = Math.max(0.0, maxFinish - Math.min(minStart, 0.0));
        double throughput = (makespan > 0) ? completed / makespan : 0.0;

        double avgBusy = 0.0, maxBusy = 0.0;
        for (double t : vmBusy.values()) { avgBusy += t; if (t > maxBusy) maxBusy = t; }
        if (!vmBusy.isEmpty()) avgBusy /= vmBusy.size();
        double imbalance = (avgBusy > 0) ? ((maxBusy - avgBusy) / avgBusy) : 0.0;

        double totalVirtualPEs = totalVMs * 1.0; // VM_PES = 1
        double utilization = (makespan > 0 && totalVirtualPEs > 0) ? (totalCpuTime / (makespan * totalVirtualPEs)) : 0.0;

        // Busy time per Host (gabungkan busy time VM yg menumpang host tsb)
        Map<Integer, Double> hostBusy = new HashMap<>();
        Set<Integer> allHosts = new HashSet<>();
        for (Vm vm : vmList) {
            if (vm.getHost() == null) continue;
            int hid = vm.getHost().getId();
            allHosts.add(hid);
            hostBusy.merge(hid, vmBusy.getOrDefault(vm.getId(), 0.0), Double::sum);
        }
        for (Integer hid : allHosts) hostBusy.putIfAbsent(hid, 0.0);

        // Estimasi energi DVFS (pakai s^3 dan utilisasi rata-rata host)
        DVFS.Result energy = dvfs.estimateEnergy(hostBusy, makespan);
        double energyKWh = energy.totalEnergyKWh;

        // Tabel
        String sep = "+-------------------------------+-------------------------------+";
        System.out.println();
        System.out.println(sep);
        System.out.printf("| %-29s | %-29s |%n", "METRIC", "VALUE");
        System.out.println(sep);
        printRow("Total CPU Time (s)", fmt2(totalCpuTime));
        printRow("Total Wait Time (s)", fmt2(totalWaitTime));
        printRow("Average Start Time (s)", fmt2(avgStart));
        printRow("Average Execution Time (s)", fmt2(avgExec));
        printRow("Average Finish Time (s)", fmt2(avgFinish));
        printRow("Throughput (cloudlets/s)", fmt4(throughput));
        printRow("Makespan (s)", fmt2(makespan));
        printRow("Makespan (HH:MM:SS)", hms(makespan));
        printRow("Imbalance Degree", fmt4(imbalance));
        printRow("Resource Utilization", fmtPercent(utilization));
        printRow("Total Energy (kWh)", fmt2(energyKWh));
        System.out.println(sep);
    }

    // ---------- IO & util ----------

    private static List<Long> loadCloudletLengths(String path) throws IOException {
        List<Long> out = new ArrayList<>(1024);
        try (BufferedReader br = Files.newBufferedReader(Paths.get(path))) {
            String line; int ln = 0;
            while ((line = br.readLine()) != null) {
                ln++;
                String s = line.trim();
                if (s.isEmpty()) continue;
                if (!s.matches("^[0-9]+$")) { System.out.println("Warning: skip line " + ln + " : " + s); continue; }
                long v = Long.parseLong(s);
                if (v <= 0) { System.out.println("Warning: skip line " + ln + " (<=0): " + v); continue; }
                out.add(v);
            }
        }
        return out;
    }

    private static void printRow(String label, String value) {
        System.out.printf("| %-29s | %-29s |%n", label, value);
    }
    private static String fmt2(double v) { return String.format(Locale.US, "%.2f", v); }
    private static String fmt4(double v) { return String.format(Locale.US, "%.4f", v); }
    private static String fmtPercent(double v01) { return String.format(Locale.US, "%.2f%%", v01 * 100.0); }
    private static String hms(double seconds) {
        long s = Math.max(0, Math.round(seconds));
        long h = s / 3600, m = (s % 3600) / 60, sec = s % 60;
        return String.format(Locale.US, "%02d:%02d:%02d", h, m, sec);
    }
}
