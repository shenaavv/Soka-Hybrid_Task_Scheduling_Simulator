package id.ac.soka.simulator;

import org.cloudsimplus.brokers.DatacenterBrokerSimple;
import org.cloudsimplus.cloudlets.Cloudlet;
import org.cloudsimplus.cloudlets.CloudletSimple;
import org.cloudsimplus.core.CloudSimPlus;
import org.cloudsimplus.datacenters.DatacenterSimple;
import org.cloudsimplus.hosts.Host;
import org.cloudsimplus.hosts.HostSimple;
import org.cloudsimplus.provisioners.ResourceProvisionerSimple;
import org.cloudsimplus.resources.Pe;
import org.cloudsimplus.resources.PeSimple;
import org.cloudsimplus.schedulers.cloudlet.CloudletSchedulerSpaceShared;
import org.cloudsimplus.schedulers.vm.VmSchedulerTimeShared;
import org.cloudsimplus.utilizationmodels.UtilizationModelFull;
import org.cloudsimplus.utilizationmodels.UtilizationModelDynamic;
import org.cloudsimplus.vms.Vm;
import org.cloudsimplus.vms.VmSimple;
import org.cloudsimplus.allocationpolicies.VmAllocationPolicyRoundRobin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.SplittableRandom;

public final class Simulator {
    private static final int TASK_COUNT = 1_000;
    private static final int HOST_COUNT = 4;
    private static final int PE_PER_HOST = 8;
    private static final long DATASET_SEED = 20_261_201L;
    private static final int ITERATIONS = 350;
    private static final int POPULATION_SIZE = 24;
    private static final double IDLE_WATTS_PER_PE = 50;
    private static final double ACTIVE_WATTS_PER_PE = 200;

    private static final List<VmSpec> VMS = List.of(
        new VmSpec(0, 1_000, 2), new VmSpec(1, 1_000, 2),
        new VmSpec(2, 1_500, 2), new VmSpec(3, 1_500, 2),
        new VmSpec(4, 2_000, 2), new VmSpec(5, 2_000, 2),
        new VmSpec(6, 2_500, 2), new VmSpec(7, 2_500, 2)
    );

    private Simulator() {}

    public static void main(String[] args) throws IOException {
        List<Task> tasks = createDataset();
        long start = System.nanoTime();
        int[] greedy = greedyMapping(tasks);
        Schedule saTs = simulatedAnnealingTabuSearch(tasks, greedy);
        double saTsOptimizerMs = elapsedMillis(start);

        start = System.nanoTime();
        Schedule gaGwo = geneticGreyWolfOptimization(tasks, greedy);
        double gaGwoOptimizerMs = elapsedMillis(start);

        int[] fcfsMapping = new int[tasks.size()];
        for (int i = 0; i < fcfsMapping.length; i++) {
            fcfsMapping[i] = i % VMS.size();
        }

        List<Result> results = List.of(
            simulate("Hybrid SA-TS", "saTs", tasks, saTs, saTsOptimizerMs),
            simulate("Hybrid GA-GWO", "gaGwo", tasks, gaGwo, gaGwoOptimizerMs),
            simulate("FCFS CloudSim Plus", "fcfs", tasks,
                evaluate(tasks, fcfsMapping), 0)
        );

        Path output = Path.of("results");
        Files.createDirectories(output);
        writeDataset(tasks, output.resolve("dataset-1000.csv"));
        writeComparison(results, output.resolve("comparison-1000.csv"));
        writeMapping(tasks, results, output.resolve("task-mapping-1000.csv"));
        writeReport(tasks, results, output.resolve("simulasi-hybrid.html"));

        System.out.printf("CloudSim Plus %s — %d tasks — %d VMs%n",
            "8.0.0", tasks.size(), VMS.size());
        results.forEach(result -> System.out.printf(
            "%-20s makespan=%9.3f s throughput=%7.3f task/s utilization=%6.2f%% energy=%12.2f J%n",
            result.name, result.makespan, result.throughput, result.utilization, result.energyJoules));
        System.out.println("Report: results/simulasi-hybrid.html");
        System.out.println("CSV: results/dataset-1000.csv, results/comparison-1000.csv, results/task-mapping-1000.csv");
    }

    private static List<Task> createDataset() {
        SplittableRandom random = new SplittableRandom(DATASET_SEED);
        List<Task> tasks = new ArrayList<>(TASK_COUNT);
        for (int id = 0; id < TASK_COUNT; id++) {
            long lengthMi = id % 5 == 0
                ? random.nextLong(8_000, 20_001)
                : random.nextLong(1_000, 5_001);
            tasks.add(new Task(id, lengthMi));
        }
        return List.copyOf(tasks);
    }

    private static int[] greedyMapping(List<Task> tasks) {
        int[] mapping = new int[tasks.size()];
        double[][] available = new double[VMS.size()][];
        for (int vm = 0; vm < VMS.size(); vm++) {
            available[vm] = new double[VMS.get(vm).pes];
        }
        for (Task task : tasks) {
            int bestVm = 0;
            double bestFinish = Double.POSITIVE_INFINITY;
            for (int vm = 0; vm < VMS.size(); vm++) {
                double finish = earliestCore(available[vm]) + (double) task.lengthMi / VMS.get(vm).mipsPerPe;
                if (finish < bestFinish) {
                    bestFinish = finish;
                    bestVm = vm;
                }
            }
            mapping[task.id] = bestVm;
            reserveCore(available[bestVm], task.lengthMi, VMS.get(bestVm).mipsPerPe);
        }
        return mapping;
    }

    private static Schedule simulatedAnnealingTabuSearch(List<Task> tasks, int[] initial) {
        SplittableRandom random = new SplittableRandom(DATASET_SEED + 1);
        Schedule current = evaluate(tasks, initial);
        Schedule best = current;
        List<String> tabu = new ArrayList<>();
        double temperature = 40;
        final int tabuTenure = 11;

        for (int iteration = 0; iteration < ITERATIONS; iteration++) {
            int taskId = random.nextInt(tasks.size());
            int nextVm = random.nextInt(VMS.size() - 1);
            if (nextVm >= current.mapping[taskId]) nextVm++;

            int previousVm = current.mapping[taskId];
            int[] candidateMapping = current.mapping.clone();
            candidateMapping[taskId] = nextVm;
            String move = taskId + ":" + nextVm + ">" + previousVm;
            Schedule candidate = evaluate(tasks, candidateMapping);
            boolean aspiration = candidate.makespan < best.makespan;
            if ((!tabu.contains(move) || aspiration)
                && (candidate.makespan <= current.makespan
                    || random.nextDouble() < Math.exp((current.makespan - candidate.makespan) / temperature))) {
                current = candidate;
                tabu.add(move);
                if (tabu.size() > tabuTenure) tabu.remove(0);
                if (current.makespan < best.makespan) best = current;
            }
            temperature *= 0.985;
        }
        return best;
    }

    private static Schedule geneticGreyWolfOptimization(List<Task> tasks, int[] initial) {
        SplittableRandom random = new SplittableRandom(DATASET_SEED + 2);
        List<Schedule> wolves = new ArrayList<>(POPULATION_SIZE);
        wolves.add(evaluate(tasks, initial));
        for (int wolf = 1; wolf < POPULATION_SIZE; wolf++) {
            int[] mapping = new int[tasks.size()];
            for (int task = 0; task < mapping.length; task++) mapping[task] = random.nextInt(VMS.size());
            wolves.add(evaluate(tasks, mapping));
        }
        wolves.sort(Comparator.comparingDouble(Schedule::makespan));
        Schedule alpha = wolves.get(0);

        for (int iteration = 0; iteration < ITERATIONS; iteration++) {
            Schedule beta = wolves.get(Math.min(1, wolves.size() - 1));
            Schedule delta = wolves.get(Math.min(2, wolves.size() - 1));
            double a = 2.0 * (1.0 - (double) iteration / ITERATIONS);
            List<Schedule> nextGeneration = new ArrayList<>(POPULATION_SIZE + 1);
            nextGeneration.add(alpha);

            for (int wolf = 0; wolf < POPULATION_SIZE; wolf++) {
                int[] mapping = new int[tasks.size()];
                for (int task = 0; task < mapping.length; task++) {
                    int leader = random.nextInt(3);
                    int guide = leader == 0 ? alpha.mapping[task]
                        : leader == 1 ? beta.mapping[task] : delta.mapping[task];
                    double influence = Math.abs(2 * a * random.nextDouble() - a);
                    mapping[task] = influence < 0.5
                        ? guide
                        : wolves.get(wolf).mapping[task];
                    if (random.nextDouble() < 0.035 * a) mapping[task] = random.nextInt(VMS.size());
                }

                if (random.nextDouble() < 0.65) {
                    int cut = random.nextInt(mapping.length);
                    System.arraycopy(alpha.mapping, cut, mapping, cut, mapping.length - cut);
                }
                if (random.nextDouble() < 0.15) {
                    int gene = random.nextInt(mapping.length);
                    mapping[gene] = random.nextInt(VMS.size());
                }
                nextGeneration.add(evaluate(tasks, mapping));
            }

            nextGeneration.sort(Comparator.comparingDouble(Schedule::makespan));
            wolves = new ArrayList<>(nextGeneration.subList(0, POPULATION_SIZE));
            alpha = wolves.get(0);
        }
        return alpha;
    }

    private static Schedule evaluate(List<Task> tasks, int[] mapping) {
        double[][] available = new double[VMS.size()][];
        for (int vm = 0; vm < VMS.size(); vm++) available[vm] = new double[VMS.get(vm).pes];

        for (Task task : tasks) {
            int vm = mapping[task.id];
            reserveCore(available[vm], task.lengthMi, VMS.get(vm).mipsPerPe);
        }
        double makespan = Arrays.stream(available).flatMapToDouble(Arrays::stream).max().orElse(0);
        return new Schedule(mapping.clone(), makespan);
    }

    private static double earliestCore(double[] cores) {
        double earliest = Double.POSITIVE_INFINITY;
        for (double availableAt : cores) earliest = Math.min(earliest, availableAt);
        return earliest;
    }

    private static void reserveCore(double[] cores, long lengthMi, double mipsPerPe) {
        int core = 0;
        for (int i = 1; i < cores.length; i++) {
            if (cores[i] < cores[core]) core = i;
        }
        cores[core] += (double) lengthMi / mipsPerPe;
    }

    private static Result simulate(String name, String key, List<Task> tasks, Schedule schedule, double optimizerMs) {
        CloudSimPlus simulation = new CloudSimPlus();
        List<Host> hosts = createHosts();
        new DatacenterSimple(simulation, hosts, new VmAllocationPolicyRoundRobin());
        DatacenterBrokerSimple broker = new DatacenterBrokerSimple(simulation);

        List<Vm> vmList = new ArrayList<>(VMS.size());
        for (VmSpec spec : VMS) {
            vmList.add(new VmSimple(spec.id, spec.mipsPerPe, spec.pes)
                .setRam(4_096).setBw(10_000).setSize(10_000)
                .setCloudletScheduler(new CloudletSchedulerSpaceShared()));
        }

        List<Cloudlet> cloudlets = new ArrayList<>(tasks.size());
        UtilizationModelFull fullUtilization = new UtilizationModelFull();
        for (Task task : tasks) {
            Cloudlet cloudlet = new CloudletSimple(task.lengthMi, 1, fullUtilization)
                .setUtilizationModelRam(new UtilizationModelDynamic(0.1))
                .setUtilizationModelBw(new UtilizationModelDynamic(0.1))
                .setFileSize(300).setOutputSize(300);
            cloudlets.add(cloudlet);
        }

        broker.submitVmList(vmList);
        broker.submitCloudletList(cloudlets);
        for (int i = 0; i < cloudlets.size(); i++) {
            broker.bindCloudletToVm(cloudlets.get(i), vmList.get(schedule.mapping[i]));
        }

        simulation.start();
        List<Cloudlet> finished = broker.getCloudletFinishedList();
        if (finished.size() != tasks.size()) {
            throw new IllegalStateException(name + " hanya menyelesaikan " + finished.size()
                + " dari " + tasks.size() + " cloudlet.");
        }

        double makespan = finished.stream().mapToDouble(Cloudlet::getFinishTime).max().orElseThrow();
        double[] busyCoreSeconds = new double[VMS.size()];
        int[] vmTaskCounts = new int[VMS.size()];
        for (int i = 0; i < finished.size(); i++) {
            Cloudlet cloudlet = finished.get(i);
            int vmId = (int) cloudlet.getVm().getId();
            busyCoreSeconds[vmId] += cloudlet.getActualCpuTime();
            vmTaskCounts[vmId]++;
        }
        double totalPes = VMS.stream().mapToInt(VmSpec::pes).sum();
        double totalBusyCoreSeconds = Arrays.stream(busyCoreSeconds).sum();
        double utilization = makespan == 0 ? 0 : totalBusyCoreSeconds / (makespan * totalPes) * 100;
        double energy = 0;
        for (int vm = 0; vm < VMS.size(); vm++) {
            double capacityCoreSeconds = makespan * VMS.get(vm).pes;
            double active = Math.min(capacityCoreSeconds, busyCoreSeconds[vm]);
            energy += active * ACTIVE_WATTS_PER_PE
                + Math.max(0, capacityCoreSeconds - active) * IDLE_WATTS_PER_PE;
        }
        return new Result(name, key, makespan, tasks.size() / makespan, utilization,
            energy, finished.size(), optimizerMs, vmTaskCounts, schedule.mapping);
    }

    private static List<Host> createHosts() {
        List<Host> hosts = new ArrayList<>(HOST_COUNT);
        for (int hostId = 0; hostId < HOST_COUNT; hostId++) {
            List<Pe> peList = new ArrayList<>(PE_PER_HOST);
            for (int pe = 0; pe < PE_PER_HOST; pe++) peList.add(new PeSimple(10_000));
            hosts.add(new HostSimple(65_536, 100_000, 1_000_000, peList)
                .setRamProvisioner(new ResourceProvisionerSimple())
                .setBwProvisioner(new ResourceProvisionerSimple())
                .setVmScheduler(new VmSchedulerTimeShared()));
        }
        return hosts;
    }

    private static void writeDataset(List<Task> tasks, Path path) throws IOException {
        StringBuilder csv = new StringBuilder("task_id,length_mi\n");
        tasks.forEach(task -> csv.append(task.id).append(',').append(task.lengthMi).append('\n'));
        Files.writeString(path, csv, StandardCharsets.UTF_8);
    }

    private static void writeComparison(List<Result> results, Path path) throws IOException {
        StringBuilder csv = new StringBuilder(
            "algorithm,tasks_completed,makespan_seconds,throughput_tasks_per_second,avg_cpu_utilization_percent,estimated_energy_joules,optimizer_wall_time_ms\n");
        for (Result result : results) {
            csv.append(result.name).append(',').append(result.tasksCompleted).append(',')
                .append(result.makespan).append(',').append(result.throughput).append(',')
                .append(result.utilization).append(',').append(result.energyJoules).append(',')
                .append(result.optimizerMs).append('\n');
        }
        Files.writeString(path, csv, StandardCharsets.UTF_8);
    }

    private static void writeMapping(List<Task> tasks, List<Result> results, Path path) throws IOException {
        StringBuilder csv = new StringBuilder("task_id,length_mi,sa_ts_vm,ga_gwo_vm,fcfs_vm\n");
        for (Task task : tasks) {
            csv.append(task.id).append(',').append(task.lengthMi);
            for (Result result : results) csv.append(',').append(result.mapping[task.id]);
            csv.append('\n');
        }
        Files.writeString(path, csv, StandardCharsets.UTF_8);
    }

    private static void writeReport(List<Task> tasks, List<Result> results, Path output) throws IOException {
        String template;
        try (var stream = Simulator.class.getResourceAsStream("/simulasi-hybrid-template.html")) {
            if (stream == null) throw new IOException("Template HTML simulasi tidak ditemukan.");
            template = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        String report = template
            .replace("__DATA__", toJson(tasks, results))
            .replace("__CLOUDSIM__", "CloudSim Plus 8.0.0")
            .replace("__SEED__", Long.toString(DATASET_SEED))
            .replace("__ITERATIONS__", Integer.toString(ITERATIONS))
            .replace("__POPULATION__", Integer.toString(POPULATION_SIZE));
        Files.writeString(output, report, StandardCharsets.UTF_8);
    }

    private static String toJson(List<Task> tasks, List<Result> results) {
        StringBuilder json = new StringBuilder("{\"taskCount\":").append(tasks.size())
            .append(",\"taskLengths\":[");
        for (int i = 0; i < tasks.size(); i++) {
            if (i > 0) json.append(',');
            json.append(tasks.get(i).lengthMi);
        }
        json.append("],\"results\":[");
        for (int r = 0; r < results.size(); r++) {
            Result result = results.get(r);
            if (r > 0) json.append(',');
            json.append("{\"name\":\"").append(result.name).append("\",\"key\":\"").append(result.key)
                .append("\",\"makespan\":").append(result.makespan)
                .append(",\"throughput\":").append(result.throughput)
                .append(",\"utilization\":").append(result.utilization)
                .append(",\"energy\":").append(result.energyJoules)
                .append(",\"completed\":").append(result.tasksCompleted)
                .append(",\"optimizerMs\":").append(result.optimizerMs)
                .append(",\"counts\":").append(intArrayJson(result.vmTaskCounts))
                .append(",\"mapping\":").append(intArrayJson(result.mapping))
                .append('}');
        }
        return json.append("]}").toString();
    }

    private static String intArrayJson(int[] values) {
        StringBuilder json = new StringBuilder("[");
        for (int i = 0; i < values.length; i++) {
            if (i > 0) json.append(',');
            json.append(values[i]);
        }
        return json.append(']').toString();
    }

    private static double elapsedMillis(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000.0;
    }

    private record Task(int id, long lengthMi) {}
    private record VmSpec(int id, double mipsPerPe, int pes) {}
    private record Schedule(int[] mapping, double makespan) {}
    private record Result(String name, String key, double makespan, double throughput,
                         double utilization, double energyJoules, int tasksCompleted,
                         double optimizerMs, int[] vmTaskCounts, int[] mapping) {}
}
