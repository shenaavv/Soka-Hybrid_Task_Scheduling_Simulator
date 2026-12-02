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

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.zip.GZIPInputStream;

public final class Simulator {
    private static final int TASK_COUNT = 1_000;
    private static final int HOST_COUNT = 4;
    private static final int PE_PER_HOST = 8;
    private static final long SAMPLE_SEED = 20_261_201L;
    private static final long REFERENCE_MIPS = 1_000;
    private static final String TRACE_VERSION = "clusterdata-2011-2";
    private static final String TRACE_SHARD = "task_events/part-00000-of-00500.csv.gz";
    private static final String TRACE_URL =
        "https://storage.googleapis.com/clusterdata-2011-2/" + TRACE_SHARD;
    private static final int ITERATIONS = 350;
    private static final int POPULATION_SIZE = 24;
    private static final int RUN_COUNT = 3;
    private static final double IDLE_WATTS_PER_PE = 50;
    private static final double ACTIVE_WATTS_PER_PE = 200;

    private static final List<VmSpec> VMS = List.of(
        new VmSpec(0, 1_000, 2), new VmSpec(1, 1_000, 2),
        new VmSpec(2, 1_500, 2), new VmSpec(3, 1_500, 2),
        new VmSpec(4, 2_000, 2), new VmSpec(5, 2_000, 2),
        new VmSpec(6, 2_500, 2), new VmSpec(7, 2_500, 2)
    );

    private Simulator() {}

    public static void main(String[] args) throws IOException, InterruptedException {
        Path traceFile = Path.of("data", "raw", "clusterdata-2011-2-task-events-part-00000.csv.gz");
        List<Task> tasks = loadGoogleTraceTasks(ensureTraceShard(traceFile), SAMPLE_SEED);
        int[] greedy = greedyMapping(tasks);
        int[] fcfsMapping = new int[tasks.size()];
        for (int i = 0; i < fcfsMapping.length; i++) {
            fcfsMapping[i] = i % VMS.size();
        }
        Schedule fcfsSchedule = evaluate(tasks, fcfsMapping);

        List<RunResult> allRuns = new ArrayList<>(RUN_COUNT);
        for (int run = 1; run <= RUN_COUNT; run++) {
            long runSeed = SAMPLE_SEED + (run - 1) * 100L;
            long start = System.nanoTime();
            Schedule saTs = simulatedAnnealingTabuSearch(tasks, greedy, runSeed + 1);
            double saTsOptimizerMs = elapsedMillis(start);

            start = System.nanoTime();
            Schedule gaGwo = geneticGreyWolfOptimization(tasks, greedy, runSeed + 2);
            double gaGwoOptimizerMs = elapsedMillis(start);

            List<Result> runResults = List.of(
                simulate("Hybrid SA-TS", "saTs", tasks, saTs, saTsOptimizerMs),
                simulate("Hybrid GA-GWO", "gaGwo", tasks, gaGwo, gaGwoOptimizerMs),
                simulate("FCFS CloudSim Plus", "fcfs", tasks, fcfsSchedule, 0)
            );
            allRuns.add(new RunResult(run, runSeed, runResults));
        }

        List<Result> averagedResults = averageResults(allRuns);
        List<Result> representativeResults = allRuns.get(allRuns.size() - 1).results();

        Path output = Path.of("results");
        Files.createDirectories(output);
        writeDataset(tasks, output.resolve("dataset-1000.csv"));
        writeComparison(averagedResults, output.resolve("comparison-1000.csv"));
        writeRunComparison(allRuns, output.resolve("comparison-runs-1000.csv"));
        writeMapping(tasks, representativeResults, output.resolve("task-mapping-1000.csv"));
        writeReport(tasks, representativeResults, output.resolve("simulasi-hybrid.html"));

        System.out.printf("CloudSim Plus %s — %d tasks — %d VMs — %d runs%n",
            "8.0.0", tasks.size(), VMS.size(), RUN_COUNT);
        for (RunResult runResult : allRuns) {
            System.out.printf("%n[Run %d/%d | seed=%d]%n", runResult.run(), RUN_COUNT, runResult.seed());
            runResult.results().forEach(result -> System.out.printf(
                "%-20s makespan=%9.3f s throughput=%7.3f task/s utilization=%6.2f%% energy=%12.2f J%n",
                result.name, result.makespan, result.throughput, result.utilization, result.energyJoules));
        }
        System.out.printf("%n[Rata-rata %d Run]%n", RUN_COUNT);
        averagedResults.forEach(result -> System.out.printf(
            "%-20s makespan=%9.3f s throughput=%7.3f task/s utilization=%6.2f%% energy=%12.2f J%n",
            result.name, result.makespan, result.throughput, result.utilization, result.energyJoules));
        System.out.println("Report: results/simulasi-hybrid.html");
        System.out.println("CSV: results/dataset-1000.csv, results/comparison-1000.csv, results/comparison-runs-1000.csv, results/task-mapping-1000.csv");
    }

    private static Path ensureTraceShard(Path traceFile) throws IOException, InterruptedException {
        if (Files.exists(traceFile) && Files.size(traceFile) > 0) return traceFile;

        Files.createDirectories(traceFile.getParent());
        Path temporaryFile = traceFile.resolveSibling(traceFile.getFileName() + ".download");
        HttpRequest request = HttpRequest.newBuilder(URI.create(TRACE_URL))
            .timeout(Duration.ofMinutes(3))
            .GET()
            .build();
        HttpResponse<Path> response = HttpClient.newHttpClient().send(
            request, HttpResponse.BodyHandlers.ofFile(temporaryFile));
        if (response.statusCode() != 200) {
            Files.deleteIfExists(temporaryFile);
            throw new IOException("Unduhan Google Cluster Trace gagal, HTTP "
                + response.statusCode() + ": " + TRACE_URL);
        }
        if (Files.size(temporaryFile) == 0) {
            Files.deleteIfExists(temporaryFile);
            throw new IOException("Unduhan Google Cluster Trace kosong: " + TRACE_URL);
        }
        return Files.move(temporaryFile, traceFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    private static List<Task> loadGoogleTraceTasks(Path traceFile, long seed) throws IOException {
        Map<TaskKey, TraceTask> traceTasks = new HashMap<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
            new GZIPInputStream(Files.newInputStream(traceFile)), StandardCharsets.UTF_8))) {
            String line;
            long lineNumber = 0;
            while ((line = reader.readLine()) != null) {
                lineNumber++;
                String[] fields = line.split(",", -1);
                if (fields.length != 13) {
                    throw new IOException("Format Google Cluster Trace tidak sesuai pada baris " + lineNumber
                        + " (diharapkan 13 kolom, ditemukan " + fields.length + ").");
                }

                try {
                    long timestampMicros = Long.parseLong(fields[0]);
                    int eventType = Integer.parseInt(fields[5]);
                    TaskKey key = new TaskKey(fields[2], Integer.parseInt(fields[3]));
                    TraceTask task = traceTasks.computeIfAbsent(key,
                        ignored -> new TraceTask(key.jobId, key.taskIndex));
                    task.accept(timestampMicros, eventType, fields[9]);
                } catch (NumberFormatException exception) {
                    throw new IOException("Nilai numerik Google Cluster Trace tidak valid pada baris "
                        + lineNumber + ".", exception);
                }
            }
        }

        List<TraceTask> completedTasks = traceTasks.values().stream()
            .filter(TraceTask::hasValidCompletedRun)
            .sorted(Comparator.comparing(TraceTask::jobId).thenComparingInt(TraceTask::taskIndex))
            .toList();
        if (completedTasks.size() < TASK_COUNT) {
            throw new IOException("Shard Google Cluster Trace hanya memiliki " + completedTasks.size()
                + " task selesai dengan CPU request dan runtime valid; diperlukan " + TASK_COUNT + ".");
        }

        List<TraceTask> sample = new ArrayList<>(completedTasks);
        SplittableRandom random = new SplittableRandom(seed);
        for (int i = sample.size() - 1; i > 0; i--) {
            int swapIndex = random.nextInt(i + 1);
            TraceTask current = sample.get(i);
            sample.set(i, sample.get(swapIndex));
            sample.set(swapIndex, current);
        }

        List<Task> tasks = new ArrayList<>(TASK_COUNT);
        for (int i = 0; i < TASK_COUNT; i++) {
            TraceTask traceTask = sample.get(i);
            double runtimeSeconds = traceTask.activeRuntimeMicros / 1_000_000.0;
            long lengthMi = Math.max(1,
                Math.round(runtimeSeconds * traceTask.cpuRequestCores * REFERENCE_MIPS));
            tasks.add(new Task(i, traceTask.jobId, traceTask.taskIndex,
                traceTask.cpuRequestCores, runtimeSeconds, lengthMi));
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

    private static Schedule simulatedAnnealingTabuSearch(List<Task> tasks, int[] initial, long seed) {
        SplittableRandom random = new SplittableRandom(seed);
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

    private static Schedule geneticGreyWolfOptimization(List<Task> tasks, int[] initial, long seed) {
        SplittableRandom random = new SplittableRandom(seed);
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
        StringBuilder csv = new StringBuilder(
            "task_id,trace_job_id,trace_task_index,cpu_request_cores,observed_runtime_seconds,length_mi\n");
        tasks.forEach(task -> csv.append(task.id).append(',').append(task.jobId).append(',')
            .append(task.traceTaskIndex).append(',').append(task.cpuRequestCores).append(',')
            .append(task.observedRuntimeSeconds).append(',').append(task.lengthMi).append('\n'));
        Files.writeString(path, csv, StandardCharsets.UTF_8);
    }

    private static List<Result> averageResults(List<RunResult> allRuns) {
        int algorithmCount = allRuns.get(0).results().size();
        List<Result> averaged = new ArrayList<>(algorithmCount);
        for (int i = 0; i < algorithmCount; i++) {
            Result template = allRuns.get(0).results().get(i);
            double makespan = 0;
            double throughput = 0;
            double utilization = 0;
            double energy = 0;
            double optimizerMs = 0;
            for (RunResult runResult : allRuns) {
                Result r = runResult.results().get(i);
                makespan += r.makespan;
                throughput += r.throughput;
                utilization += r.utilization;
                energy += r.energyJoules;
                optimizerMs += r.optimizerMs;
            }
            int count = allRuns.size();
            averaged.add(new Result(
                template.name, template.key,
                makespan / count, throughput / count, utilization / count,
                energy / count, template.tasksCompleted, optimizerMs / count,
                template.vmTaskCounts, template.mapping
            ));
        }
        return averaged;
    }

    private static void writeRunComparison(List<RunResult> allRuns, Path path) throws IOException {
        StringBuilder csv = new StringBuilder(
            "run,seed,algorithm,tasks_completed,makespan_seconds,throughput_tasks_per_second,avg_cpu_utilization_percent,estimated_energy_joules,optimizer_wall_time_ms\n");
        for (RunResult runResult : allRuns) {
            for (Result result : runResult.results()) {
                csv.append(runResult.run()).append(',').append(runResult.seed()).append(',')
                    .append(result.name).append(',').append(result.tasksCompleted).append(',')
                    .append(result.makespan).append(',').append(result.throughput).append(',')
                    .append(result.utilization).append(',').append(result.energyJoules).append(',')
                    .append(result.optimizerMs).append('\n');
            }
        }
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
        StringBuilder csv = new StringBuilder(
            "task_id,trace_job_id,trace_task_index,cpu_request_cores,observed_runtime_seconds,length_mi,sa_ts_vm,ga_gwo_vm,fcfs_vm\n");
        for (Task task : tasks) {
            csv.append(task.id).append(',').append(task.jobId).append(',')
                .append(task.traceTaskIndex).append(',').append(task.cpuRequestCores).append(',')
                .append(task.observedRuntimeSeconds).append(',').append(task.lengthMi);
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
            .replace("__SEED__", Long.toString(SAMPLE_SEED))
            .replace("__TRACE_VERSION__", TRACE_VERSION)
            .replace("__TRACE_SHARD__", TRACE_SHARD)
            .replace("__ITERATIONS__", Integer.toString(ITERATIONS))
            .replace("__POPULATION__", Integer.toString(POPULATION_SIZE));
        Files.writeString(output, report, StandardCharsets.UTF_8);
    }

    private static String toJson(List<Task> tasks, List<Result> results) {
        StringBuilder json = new StringBuilder("{\"taskCount\":").append(tasks.size())
            .append(",\"sampleSeed\":").append(SAMPLE_SEED)
            .append(",\"traceVersion\":\"").append(TRACE_VERSION).append('"')
            .append(",\"traceShard\":\"").append(TRACE_SHARD).append('"')
            .append(",\"taskLengths\":[");
        for (int i = 0; i < tasks.size(); i++) {
            if (i > 0) json.append(',');
            json.append(tasks.get(i).lengthMi);
        }
        json.append("],\"tasks\":[");
        for (int i = 0; i < tasks.size(); i++) {
            Task task = tasks.get(i);
            if (i > 0) json.append(',');
            json.append("{\"jobId\":\"").append(task.jobId)
                .append("\",\"traceTaskIndex\":").append(task.traceTaskIndex)
                .append(",\"cpuRequestCores\":").append(task.cpuRequestCores)
                .append(",\"observedRuntimeSeconds\":").append(task.observedRuntimeSeconds)
                .append('}');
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

    private record Task(int id, String jobId, int traceTaskIndex, double cpuRequestCores,
                        double observedRuntimeSeconds, long lengthMi) {}
    private record TaskKey(String jobId, int taskIndex) {}
    private record VmSpec(int id, double mipsPerPe, int pes) {}
    private record Schedule(int[] mapping, double makespan) {}
    private record RunResult(int run, long seed, List<Result> results) {}
    private record Result(String name, String key, double makespan, double throughput,
                         double utilization, double energyJoules, int tasksCompleted,
                         double optimizerMs, int[] vmTaskCounts, int[] mapping) {}

    private static final class TraceTask {
        private final String jobId;
        private final int taskIndex;
        private double cpuRequestCores;
        private long scheduledAtMicros = -1;
        private long activeRuntimeMicros;
        private boolean finished;

        private TraceTask(String jobId, int taskIndex) {
            this.jobId = jobId;
            this.taskIndex = taskIndex;
        }

        private void accept(long timestampMicros, int eventType, String cpuRequest) {
            if (eventType == 0 && !cpuRequest.isBlank()) {
                double requestedCores = Double.parseDouble(cpuRequest);
                if (Double.isFinite(requestedCores) && requestedCores > 0) {
                    this.cpuRequestCores = requestedCores;
                }
            } else if (eventType == 1) {
                if (scheduledAtMicros < 0) scheduledAtMicros = timestampMicros;
            } else if (eventType >= 2 && eventType <= 6) {
                if (scheduledAtMicros >= 0 && timestampMicros > scheduledAtMicros) {
                    activeRuntimeMicros += timestampMicros - scheduledAtMicros;
                }
                scheduledAtMicros = -1;
                if (eventType == 4) finished = true;
            }
        }

        private boolean hasValidCompletedRun() {
            return finished && cpuRequestCores > 0 && activeRuntimeMicros > 0;
        }

        private String jobId() {
            return jobId;
        }

        private int taskIndex() {
            return taskIndex;
        }
    }
}
