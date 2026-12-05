/*
 * Перенесено из Celeritas (https://github.com/GTNewHorizons/Celeritas, ветка nh-main,
 * org.embeddedt.embeddium.impl.render.chunk.compile.executor.ChunkBuilder) — форк Embeddium/Sodium.
 * Copyright (C) JellySquid (Sodium), embeddedt (Embeddium), Celeritas/GTNH contributors.
 * изменено для MC189 1.8.9: число потоков «ядра − 2, не меньше 1» (и не больше, чем позволяет куча, 64 МБ на поток),
 * очередь — LinkedBlockingDeque (важные задачи в начало), без адаптивного планирования и кражи задач главным потоком,
 * буферы сборки — у задачи (контексты менеджера), а не у потока; Java 8.
 *
 * This file is part of the mc189-render module and is licensed under the GNU Lesser General Public License,
 * version 3, as published by the Free Software Foundation (see LICENSE-LGPL-3.0.txt and LICENSE-GPL-3.0.txt
 * in this directory). This program is distributed WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */
package mc189.render;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Пул потоков сборки секций. */
public final class ChunkBuilder {
    /** Megabytes of heap required per chunk builder thread (cap for small heaps). */
    private static final int MBS_PER_CHUNK_BUILDER = 64;

    private final LinkedBlockingDeque<Runnable> queue = new LinkedBlockingDeque<Runnable>();
    private final List<Thread> threads = new ArrayList<Thread>();
    private final AtomicInteger busy = new AtomicInteger();
    private volatile boolean running = true;
    static volatile boolean loggedError;

    public ChunkBuilder(int count) {
        for (int i = 0; i < count; i++) {
            Thread t = new Thread(new Worker(), "MC189 Chunk Builder #" + i);
            t.setDaemon(true);
            t.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
            t.start();
            threads.add(t);
        }
    }

    /** Потоков сборки: ядра − 2 (главному и драйверу), не меньше 1, не больше чем позволяет куча. */
    public static int optimalThreadCount() {
        int cores = Runtime.getRuntime().availableProcessors();
        long memoryMb = Runtime.getRuntime().maxMemory() / (1024L * 1024L);
        int maxBuilders = Math.max(1, (int) (memoryMb / MBS_PER_CHUNK_BUILDER));
        return Math.max(1, Math.min(cores - 2, maxBuilders));
    }

    public void submit(Runnable job, boolean important) {
        if (!running) return;
        if (important) queue.addFirst(job);
        else queue.addLast(job);
    }

    public int queued() {
        return queue.size();
    }

    public int busy() {
        return busy.get();
    }

    public int threads() {
        return threads.size();
    }

    /** Остановить потоки; начатые задачи доработают, их результаты менеджер уже не возьмёт. */
    public void shutdown() {
        running = false;
        queue.clear();
        for (Thread t : threads) t.interrupt();
        threads.clear();
    }

    private final class Worker implements Runnable {
        @Override
        public void run() {
            while (running) {
                Runnable job;
                try {
                    job = queue.poll(250, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    continue;
                }
                if (job == null) continue;
                busy.incrementAndGet();
                try {
                    job.run();
                } catch (Throwable t) {
                    if (!loggedError) {
                        loggedError = true;
                        System.err.println("[render] ошибка в потоке сборки: " + t);
                        t.printStackTrace();
                    }
                } finally {
                    busy.decrementAndGet();
                }
            }
        }
    }
}
