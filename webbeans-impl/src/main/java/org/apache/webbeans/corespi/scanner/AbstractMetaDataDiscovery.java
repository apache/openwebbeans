/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.webbeans.corespi.scanner;


import static java.util.function.Function.identity;
import static java.util.stream.Collectors.toMap;

import jakarta.annotation.Nonnull;
import org.apache.webbeans.config.OWBLogConst;
import org.apache.webbeans.config.OpenWebBeansConfiguration;
import org.apache.webbeans.config.WebBeansContext;
import org.apache.webbeans.corespi.scanner.xbean.CdiArchive;
import org.apache.webbeans.corespi.scanner.xbean.OwbAnnotationFinder;
import org.apache.webbeans.corespi.scanner.xbean.ThreadSafeUserFilter;
import org.apache.webbeans.deployment.StereoTypeModel;
import org.apache.webbeans.exception.WebBeansDeploymentException;
import org.apache.webbeans.logger.WebBeansLoggerFacade;
import org.apache.webbeans.spi.BDABeansXmlScanner;
import org.apache.webbeans.spi.BdaScannerService;
import org.apache.webbeans.spi.BeanArchiveService;
import org.apache.webbeans.spi.BeanArchiveService.BeanDiscoveryMode;
import org.apache.webbeans.spi.annotations.ThreadSafe;
import org.apache.webbeans.util.AnnotationUtil;
import org.apache.webbeans.util.ClassUtil;
import org.apache.webbeans.util.UrlSet;
import org.apache.webbeans.util.WebBeansUtil;
import org.apache.xbean.finder.AnnotationFinder;
import org.apache.xbean.finder.ClassLoaders;
import org.apache.xbean.finder.archive.Archive;
import org.apache.xbean.finder.filter.Filter;
import org.apache.xbean.finder.util.Files;

import jakarta.decorator.Decorator;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.inject.Stereotype;
import jakarta.interceptor.Interceptor;

import java.io.File;
import java.io.IOException;
import java.lang.annotation.Annotation;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;

public abstract class AbstractMetaDataDiscovery implements BdaScannerService
{
    protected static final Logger logger = WebBeansLoggerFacade.getLogger(AbstractMetaDataDiscovery.class);

    public static final String META_INF_BEANS_XML = "META-INF/beans.xml";

    // with more threads the largest archive bounds the scan time whatever the submission order is,
    // so sorting the archives only pays off when threads are scarce
    private static final int LPT_MAX_THREADS = 4;

    // via constant to also adopt to shading.
    private static final String DEPENDENT_CLASS = Dependent.class.getName();

    private Map<String, Boolean> annotationCache = new HashMap<>();

    private BeanArchiveService beanArchiveService;

    /**
     * Location of the beans.xml files.
     * Since CDI-1.1 (OWB-2.0) this also includes 'implicit bean archives.
     * Means URLs of JARs which do not have a beans.xml marker file.
     */
    private final UrlSet beanArchiveLocations = new UrlSet();

    /**
     * This Map contains the corresponding deployment URL for each beans.xml locations.
     *
     * key: the beans.xml externalForm
     * value: the corresponding base URL
     *
     * We store this information since not all containers and storages do support
     * new URL(...).
     */
    protected final Map<String, URL> beanDeploymentUrls = new HashMap<>();

    /**
     * for having proper scan mode 'SCOPED' support we need to know which bean class
     * has which beans.xml.
     */
    private Map<BeanArchiveService.BeanArchiveInformation, Set<Class<?>>> beanClassesPerBda;

    protected List<OwbAnnotationFinder> annotationFinders;


    protected String[] scanningExcludes;

    protected ClassLoader loader;
    protected boolean isBDAScannerEnabled;
    protected BDABeansXmlScanner bdaBeansXmlScanner;
    protected WebBeansContext webBeansContext;

    protected void initFinder()
    {
        if (annotationFinders != null)
        {
            return;
        }

        annotationFinders = new ArrayList<>();

        final WebBeansContext webBeansContext = webBeansContext();
        if (beanArchiveService == null)
        {
            beanArchiveService = webBeansContext.getBeanArchiveService();
        }

        Filter userFilter = webBeansContext.getService(Filter.class);

        Map<String, URL> beanDeploymentUrls = getBeanDeploymentUrls();
        if (!webBeansContext.getOpenWebBeansConfiguration().getScanExtensionJars())
        {
            webBeansContext.getExtensionLoader().loadExtensionServices();

            final Set<URL> extensionJars = webBeansContext.getExtensionLoader().getExtensionJars();
            beanDeploymentUrls = extensionJars.isEmpty() ? beanDeploymentUrls : beanDeploymentUrls.entrySet().stream()
                    .filter(it -> !extensionJars.contains(it.getValue()))
                    .collect(toMap(Map.Entry::getKey, Map.Entry::getValue));
            extensionJars.clear(); // no more needed
        }

        final var debug = logger.isLoggable(Level.FINE);
        final var scanStart = debug ? System.nanoTime() : 0L;

        int numCpus = Runtime.getRuntime().availableProcessors();
        int numThreads = Math.min(
                Math.min(webBeansContext.getOpenWebBeansConfiguration().getScannerServiceMaxThreads(), numCpus),
            (beanDeploymentUrls.size() / 2) /* uber jars */);

        Archive customArchive = getAdditionalArchive();
        final URL customArchiveOwner = customArchiveOwner(beanDeploymentUrls.values(), customArchive);
        if (customArchive != null && beanDeploymentUrls.isEmpty())
        {
            annotationFinders.add(new OwbAnnotationFinder(new CdiArchive(
                    beanArchiveService, WebBeansUtil.getCurrentClassLoader(),
                    Collections.emptyList(), userFilter, customArchive)));
        }
        else if (numThreads <= 1)
        {
            // single threaded scanning
            for (URL beanDeploymentUrl : beanDeploymentUrls.values())
            {
                annotationFinders.add(createOwbAnnotationFinder(
                        beanDeploymentUrl, userFilter, beanDeploymentUrl == customArchiveOwner ? customArchive : null));
            }
        }
        else
        {
            // filter is by design single threaded so if not enforced to be thread safe just make it working
            // it is likely the cpu will burn on the jar deflation more than the filter so fill not hurt that much
            // If a filter is marked as ThreadSafe, then we don't wrap it.
            if (userFilter != null && !(userFilter.getClass().isAnnotationPresent(ThreadSafe.class)))
            {
                userFilter = ThreadSafeUserFilter.wrap(userFilter);
            }

            final var urls = new ArrayList<>(beanDeploymentUrls.values());
            final var sizes = new HashMap<String, Long>(urls.size());
            for (final URL url : urls)
            {
                // resolve the bda info on the caller thread, the service can mutate its cache on misses
                beanArchiveService.getBeanArchiveInformation(url);
                sizes.put(url.toExternalForm(), estimateArchiveSize(url));
            }
            if (numThreads <= LPT_MAX_THREADS)
            {
                // few threads: scan biggest jars first (greedy LPT packing)
                urls.sort(Comparator.comparingLong((URL url) -> sizes.get(url.toExternalForm())).reversed());
            }

            final long sliceSize = webBeansContext.getOpenWebBeansConfiguration().getScannerServiceSliceSize();

            // multithreaded scanning, big archives are scanned by concurrent slices merged afterwards
            ExecutorService executor = newNamedPool(numThreads, "owb-scanner-");
            List<List<CompletableFuture<OwbAnnotationFinder>>> futures = new ArrayList<>(urls.size());

            final var filter = userFilter;
            try
            {
                for (URL beanDeploymentUrl : urls)
                {
                    final var archive = beanDeploymentUrl == customArchiveOwner ? customArchive : null;
                    final int slices = sliceCount(sizes.get(beanDeploymentUrl.toExternalForm()), sliceSize, numThreads);
                    final var group = new ArrayList<CompletableFuture<OwbAnnotationFinder>>(slices);
                    for (int i = 0; i < slices; i++)
                    {
                        final var sliceFilter = slices <= 1 ? filter : sliceFilter(filter, slices, i);
                        group.add(CompletableFuture.supplyAsync(
                                () -> createOwbAnnotationFinder(beanDeploymentUrl, sliceFilter, archive), executor));
                    }
                    futures.add(group);
                }

                for (List<CompletableFuture<OwbAnnotationFinder>> group : futures)
                {
                    try
                    {
                        final var finder = group.get(0).get();
                        for (int i = 1; i < group.size(); i++)
                        {
                            finder.merge(group.get(i).get());
                        }
                        annotationFinders.add(finder);
                    }
                    catch (CompletionException ce)
                    {
                        Throwable t = ce.getCause();
                        throw new WebBeansDeploymentException(t);
                    }
                    catch (ExecutionException e)
                    {
                        throw new WebBeansDeploymentException(e);
                    }
                    catch (InterruptedException e)
                    {
                        logger.info("Interrupted, aborting MetaDataDiscovery");
                    }
                }
            }
            finally
            {
                executor.shutdown();
            }
        }

        if (debug)
        {
            logger.fine("Scanned " + beanDeploymentUrls.size() + " bean archives with " + Math.max(1, numThreads) +
                    " thread(s) in " + (System.nanoTime() - scanStart) / 1_000_000 + "ms");
        }
    }

    @Nonnull
    private OwbAnnotationFinder createOwbAnnotationFinder(URL beanDeploymentUrl, Filter userFilter, Archive customArchive)
    {
        final var start = logger.isLoggable(Level.FINE) ? System.nanoTime() : -1L;
        CdiArchive archive = new CdiArchive(
            beanArchiveService, WebBeansUtil.getCurrentClassLoader(),
            Collections.singletonList(beanDeploymentUrl), userFilter, customArchive);
        final var finder = new OwbAnnotationFinder(archive);
        if (start >= 0)
        {
            final var classes = archive.classesByUrl().values().stream()
                    .mapToLong(found -> found.getClassNames().size())
                    .sum();
            logger.fine("Scanned " + classes + " classes from " + beanDeploymentUrl +
                    " in " + (System.nanoTime() - start) / 1_000_000 + "ms");
        }
        return finder;
    }

    // the single deployment url whose finder scans the additional archive, avoids scanning it once per url
    private static URL customArchiveOwner(final Collection<URL> urls, final Archive customArchive)
    {
        if (customArchive == null || urls.isEmpty())
        {
            return null;
        }
        return urls.stream()
                .filter(url -> "openwebbeans".equals(url.getProtocol()))
                .findFirst()
                .orElseGet(() -> urls.iterator().next());
    }

    // how many concurrent slices to scan an archive with, 1 disables the slicing for it
    private static int sliceCount(final long size, final long sliceSize, final int maxSlices)
    {
        if (sliceSize <= 0 || size == Long.MAX_VALUE || size < sliceSize)
        {
            return 1;
        }
        return (int) Math.min(maxSlices, (size + sliceSize - 1) / sliceSize);
    }

    private static Filter sliceFilter(final Filter userFilter, final int slices, final int slice)
    {
        return name -> Math.floorMod(name.hashCode(), slices) == slice && (userFilter == null || userFilter.accept(name));
    }

    private static ExecutorService newNamedPool(final int numThreads, final String prefix)
    {
        final var threadId = new AtomicInteger();
        return Executors.newFixedThreadPool(numThreads, task -> new Thread(task, prefix + threadId.incrementAndGet()));
    }

    // estimated scanning cost of an archive, only used to order the parallel scan
    private static long estimateArchiveSize(final URL url)
    {
        try
        {
            final var file = Files.toFile(url);
            if (file == null)
            {
                return Long.MAX_VALUE; // unknown protocol, assume it is big to scan it first
            }
            if (file.isFile())
            {
                return file.length();
            }
            return -1L; // directory (exploded classes), no decompression needed so scan it last
        }
        catch (final RuntimeException re)
        {
            return Long.MAX_VALUE;
        }
    }

    // must not be called > 1 since we don't know what children do there
    protected Archive getAdditionalArchive()
    {
        return null;
    }

    /**
     * @return list of beans.xml locations or implicit bean archives
     * @deprecated just here for backward compat reasons
     */
    protected Iterable<URL> getBeanArchiveUrls()
    {
        return beanArchiveLocations;
    }

    public List<OwbAnnotationFinder> getAnnotationFinders()
    {
        return annotationFinders;
    }

    /**
     * @return URLs of all classpath entries which
     */
    public Map<String, URL> getBeanDeploymentUrls()
    {
        return beanDeploymentUrls;
    }

    /**
     * Configure the Web Beans Container with deployment information and fills
     * annotation database and beans.xml stream database.
     *
     * @throws org.apache.webbeans.exception.WebBeansConfigurationException if any run time exception occurs
     */
    @Override
    public void scan() throws WebBeansDeploymentException
    {
        try
        {
            configure();
            initFinder();
        }
        catch (Exception e)
        {
            throw new WebBeansDeploymentException(e);
        }
    }

    protected abstract void configure();

    /**
     * Since CDI-1.1 this is actually more a 'findBdaBases' as it also
     * picks up jars without marker file.
     * This will register all 'explicit' Bean Archives, aka all
     * META-INF/beans.xml resources on the classpath. Those will
     * be added including the META-INF/beans.xml in the URL.
     *
     * We will also add all other classpath locations which do not
     * have the beans.xml marker file, the 'implicit bean archives'.
     * In this case the URL will point to the root of the classpath entry.
     *
     * @param loader the ClassLoader which should be used
     *
     * @see #getBeanArchiveUrls()
     * @see #getBeanDeploymentUrls()
     */
    protected void registerBeanArchives(ClassLoader loader)
    {
        this.loader = loader;

        try
        {
            final Set<URL> classPathUrls = ClassLoaders.findUrls(loader);
            Map<File, URL> classpathFiles = toFiles(classPathUrls);

            // first step: get all META-INF/beans.xml marker files
            Enumeration<URL> beansXmlUrls = loader.getResources(META_INF_BEANS_XML);
            while (beansXmlUrls.hasMoreElements())
            {
                URL beansXmlUrl = beansXmlUrls.nextElement();
                addWebBeansXmlLocation(beansXmlUrl);

                if (classpathFiles == null) // handle protocols out if [jar,file] set
                {
                    // second step: remove the corresponding classpath entry if we found an explicit beans.xml
                    String beansXml = beansXmlUrl.toExternalForm();
                    beansXml = stripProtocol(beansXml);

                    Iterator<URL> cpIt = classPathUrls.iterator(); // do not use Set<URL> remove as this would trigger hashCode -> DNS
                    while (cpIt.hasNext())
                    {
                        URL cpUrl = cpIt.next();
                        if (beansXml.startsWith(stripProtocol(cpUrl.toExternalForm())))
                        {
                            cpIt.remove();
                            addDeploymentUrl(beansXml, cpUrl);
                            break;
                        }
                    }
                }
                else
                {
                    File key = Files.toFile(beansXmlUrl);
                    URL url = classpathFiles.remove(key);
                    if (url == null &&
                            "beans.xml".equals(key.getName()) &&
                            key.getParentFile() != null &&
                            "META-INF".equals(key.getParentFile().getName()))
                    {
                        key = key.getParentFile().getParentFile();
                        url = classpathFiles.remove(key);
                    }
                    if (url != null)
                    {
                        addDeploymentUrl(beansXmlUrl.toExternalForm(), url);
                    }
                }
            }

            boolean onlyBeansXmlJars = webBeansContext().getOpenWebBeansConfiguration().scanOnlyBeansXmlJars();
            if (!onlyBeansXmlJars)
            {
                // third step: remove all jars we know they do not contain any CDI beans
                filterExcludedJars(classPathUrls);
                if (classpathFiles != null)
                {
                    classpathFiles = classpathFiles.entrySet().stream()
                            .filter(e -> classPathUrls.contains(e.getValue()))
                            .collect(toMap(Map.Entry::getKey, Map.Entry::getValue));
                }

                // forth step: add all 'implicit bean archives'
                for (URL url : (classpathFiles == null ? classPathUrls : classpathFiles.values()))
                {
                    if (isBdaUrlEnabled(url))
                    {
                        addWebBeansXmlLocation(url);
                        addDeploymentUrl(url.toExternalForm(), url);
                    }
                }
            }
        }
        catch (IOException e)
        {
            throw new RuntimeException(e);
        }
    }

    protected Map<File, URL> toFiles(final Set<URL> classPathUrls)
    {
        try
        {
            final Map<File, URL> collected = classPathUrls.stream()
                    .collect(toMap(Files::toFile, identity(), (a, b) -> a));
            if (collected.containsKey(null)) // not a known protocol
            {
                return null;
            }
            return collected;
        }
        catch (final RuntimeException re)
        {
            return null;
        }
    }

    /**
     * Get rid of any protocol header from the url externalForm
     * @param urlPath
     */
    protected String stripProtocol(String urlPath)
    {
        int pos = urlPath.lastIndexOf(":/");
        if (pos > 0)
        {
            return urlPath.substring(pos+1);
        }

        return urlPath;
    }

    protected void filterExcludedJars(Set<URL> classPathUrls)
    {
        classPathUrls.removeIf(this::isExcludedJar);
    }
    
    protected boolean isExcludedJar(URL url)
    {
        String path = url.toExternalForm();   
        // TODO: should extract file path and test file.getName(), not the whole path
        // + should be configurable
        int knownJarIdx = isExcludedJar(path);
        // -Prun-its openwebbeans-tomcat7 in path but WEB-INF/classes
        if (knownJarIdx > 0 && knownJarIdx < path.indexOf(".jar"))
        {
            //X TODO this should be much more actually
            //X TODO we might need to configure it via files
            return true;
        }
        else
        {
            if (path.contains("geronimo-"))
            {
                // we could check for META-INF/maven/org.apache.geronimo.specs presence there but this is faster
                final File file = Files.toFile(url);
                if (file != null)
                {
                    final String filename = file.getName();
                    if (filename.startsWith("geronimo-") && filename.contains("_spec"))
                    {
                        return true;
                    }
                }
            }
        }
        
        return false;
    }

    protected int isExcludedJar(String path)
    {
        // lazy init - required when using DS CdiTestRunner
        initScanningExcludes();

        for (String p : scanningExcludes)
        {
            int i = path.indexOf(p);
            if (i > 0)
            {
                return i;
            }
        }
        return -1;
    }


    @Override
    public void release()
    {
        annotationFinders = null;
        loader = null;
        annotationCache.clear();
    }


    /**
     * Add an URL for a deployment later on
     * @param beansXml
     * @param cpUrl
     */
    protected void addDeploymentUrl(String beansXml, URL cpUrl)
    {
        beanDeploymentUrls.put(beansXml, cpUrl);
    }

    /**
     * This method could filter out known JARs or even JVM classpaths which
     * shall not be considered bean archives.
     *
     * @return whether the URL is a bean archive or not
     */
    protected boolean isBdaUrlEnabled(URL bdaUrl)
    {
        return true;
    }


    @Override
    public void init(Object object)
    {
        // set per BDA beans.xml flag here because setting it in constructor
        // occurs before
        // properties are loaded.
        String usage = WebBeansContext.currentInstance().getOpenWebBeansConfiguration().getProperty(OpenWebBeansConfiguration.USE_BDA_BEANSXML_SCANNER);
        isBDAScannerEnabled = Boolean.parseBoolean(usage);

        initScanningExcludes();
    }

    public void initScanningExcludes()
    {
        if (scanningExcludes == null)
        {
            OpenWebBeansConfiguration owbConfiguration = WebBeansContext.currentInstance().getOpenWebBeansConfiguration();
            String scanningExcludesProperty = owbConfiguration.getProperty(OpenWebBeansConfiguration.SCAN_EXCLUSION_PATHS);
            List<String> excludes = owbConfiguration.splitValues(scanningExcludesProperty);
            scanningExcludes = excludes.toArray(new String[0]);
        }
    }

    /**
     * add the given beans.xml path to the locations list
     * @param beanArchiveUrl location path
     */
    protected void addWebBeansXmlLocation(URL beanArchiveUrl)
    {
        // just the logging there to let children customize the way it is printed out,
        // no logic there but in doAddWebBeansXmlLocation(URL) please
        if(logger.isLoggable(Level.INFO))
        {
            logger.info("added beans archive URL: " + beanArchiveUrl.toExternalForm());
        }
        doAddWebBeansXmlLocation(beanArchiveUrl);
    }

    protected void doAddWebBeansXmlLocation(URL beanArchiveUrl)
    {
        beanArchiveLocations.add(beanArchiveUrl);

        // and also scan the bean archive!
        if (beanArchiveService == null)
        {

            beanArchiveService = webBeansContext().getBeanArchiveService();
        }

        // just to trigger the creation
        beanArchiveService.getBeanArchiveInformation(beanArchiveUrl);
    }


    /**
     * This method only gets called if the initialisation is done already.
     * It will collect all the classes from all the BDAs it can find.
     */
    public Map<BeanArchiveService.BeanArchiveInformation, Set<Class<?>>> getBeanClassesPerBda()
    {
        if (beanClassesPerBda == null)
        {
            beanClassesPerBda = new HashMap<>();
            ClassLoader loader = WebBeansUtil.getCurrentClassLoader();
            WebBeansContext webBeansContext = webBeansContext();
            boolean dontSkipNCDFT = !webBeansContext.getOpenWebBeansConfiguration().isSkipNoClassDefFoundErrorTriggers();

            final int numCpus = webBeansContext.getWebBeansUtil().getNumCpuCoresToUse();
            final int numThreads = Math.min(webBeansContext.getOpenWebBeansConfiguration().getBeanDeployerMaxThreads(), numCpus);

            ExecutorService executor = newNamedPool(numThreads, "owb-bda-loader-");
            List<CompletableFuture<Map<BeanArchiveService.BeanArchiveInformation, Set<Class<?>>>>> futures = new ArrayList<>(annotationFinders.size());
            try
            {
                for (OwbAnnotationFinder annotationFinder : annotationFinders)
                {
                    futures.add(CompletableFuture.supplyAsync(() ->
                    {
                        Map<BeanArchiveService.BeanArchiveInformation, Set<Class<?>>> classesPerBeanArchiveInfo = new HashMap<>();
                        for (CdiArchive.FoundClasses foundClasses : annotationFinder.getCdiArchive().classesByUrl().values())
                        {
                            Set<Class<?>> classSet = new HashSet<>();
                            boolean scanModeAnnotated = BeanDiscoveryMode.ANNOTATED == foundClasses.getBeanArchiveInfo().getBeanDiscoveryMode();
                            for (String className : foundClasses.getClassNames())
                            {
                                try
                                {
                                    if (scanModeAnnotated)
                                    {
                                        // in this case we need to find out whether we should keep this class in the Archive
                                        AnnotationFinder.ClassInfo classInfo = annotationFinder.getClassInfo(className);
                                        if (classInfo == null || !isBeanAnnotatedClass(classInfo))
                                        {
                                            continue;
                                        }
                                    }

                                    Class<?> clazz = ClassUtil.getClassFromName(className, loader, dontSkipNCDFT);
                                    if (clazz != null)
                                    {
                                        // we can add this class cause it has been loaded completely
                                        classSet.add(clazz);
                                    }
                                }
                                catch (NoClassDefFoundError e)
                                {
                                    if (isAnonymous(className))
                                    {
                                        if (logger.isLoggable(Level.FINE))
                                        {
                                            logger.log(Level.FINE, OWBLogConst.WARN_0018, new Object[]{className, e.toString()});
                                        }
                                    }
                                    else if (logger.isLoggable(Level.WARNING))
                                    {
                                        logger.log(Level.WARNING, OWBLogConst.WARN_0018, new Object[]{className, e.toString()});
                                    }
                                }
                            }
                            classesPerBeanArchiveInfo.put(foundClasses.getBeanArchiveInfo(), classSet);
                        }
                        return classesPerBeanArchiveInfo;
                    }, executor));
                }

                for (CompletableFuture<Map<BeanArchiveService.BeanArchiveInformation, Set<Class<?>>>> f : futures)
                {
                    try
                    {
                        beanClassesPerBda.putAll(f.get());
                    }
                    catch (CompletionException ce)
                    {
                        Throwable t = ce.getCause();
                        throw new WebBeansDeploymentException(t);
                    }
                    catch (ExecutionException e)
                    {
                        throw new WebBeansDeploymentException(e);
                    }
                    catch (InterruptedException e)
                    {
                        logger.info("Interrupted, aborting MetaDataDiscovery");
                    }
                }
            }
            finally
            {
                executor.shutdown();
            }

        }
        return beanClassesPerBda;
    }

    private boolean isAnonymous(final String className)
    {
        final int start = className.lastIndexOf('$');
        if (start <= 0)
        {
            return false;
        }
        try
        {
            Integer.parseInt(className.substring(start + 1));
            return true;
        }
        catch (final NumberFormatException nfe)
        {
            return false;
        }
    }

    /* (non-Javadoc)
     * @see org.apache.webbeans.corespi.ScannerService#getBeanClasses()
     */
    @Override
    public Set<Class<?>> getBeanClasses()
    {
        // do nothing, getBeanClasses() should not get invoked anymore
        return Collections.EMPTY_SET;
    }

    /**
     * This method is called for classes from bean archives with
     * bean-discovery-mode 'annotated'.
     *
     * This method is intended to be overwritten in integration scenarios and e.g.
     * allows to add other criterias for keeping the class.
     *
     * @param classInfo
     * @return true if this class should be kept and further get picked up as CDI Bean
     */
    protected boolean isBeanAnnotatedClass(AnnotationFinder.ClassInfo classInfo)
    {
        // check whether this class has 'scope' annotations or a stereotype
        for (AnnotationFinder.AnnotationInfo annotationInfo : classInfo.getAnnotations())
        {
            if (Interceptor.class.getName().equals(annotationInfo.getName()) ||
                    Decorator.class.getName().equals(annotationInfo.getName()) ||
                    isBeanAnnotation(annotationInfo))
            {
                return true;
            }
        }
        return false;
    }

    protected boolean isBeanAnnotation(AnnotationFinder.AnnotationInfo annotationInfo)
    {
        String annotationName = annotationInfo.getName();

        Boolean isBeanAnnotation = annotationCache.get(annotationName);
        if (isBeanAnnotation != null)
        {
            return isBeanAnnotation;
        }

        try
        {
            Class<? extends Annotation> annotationType = (Class<? extends Annotation>) WebBeansUtil.getCurrentClassLoader().loadClass(annotationName);

            isBeanAnnotation = DEPENDENT_CLASS.equals(annotationName) || webBeansContext().getBeanManagerImpl().isNormalScope(annotationType);
            if (!isBeanAnnotation)
            {
                // Annotated discovery requires the @Stereotype marker, including one added during BCE discovery.
                isBeanAnnotation = annotationType.isAnnotationPresent(Stereotype.class)
                        || webBeansContext().getStereoTypeManager().getStereoTypeModel(annotationName) instanceof StereoTypeModel model
                        && AnnotationUtil.hasAnnotation(model.getDefinition(), Stereotype.class);
            }
            annotationCache.put(annotationName, isBeanAnnotation);

            return isBeanAnnotation;
        }
        catch (ClassNotFoundException e)
        {
            return false;
        }
    }


    @Override
    public Set<URL> getBeanXmls()
    {
        return Collections.unmodifiableSet(beanArchiveLocations);
    }

    @Override
    public BDABeansXmlScanner getBDABeansXmlScanner()
    {
        return bdaBeansXmlScanner;
    }

    @Override
    public boolean isBDABeansXmlScanningEnabled()
    {
        return isBDAScannerEnabled;
    }

    protected WebBeansContext webBeansContext()
    {
        if (webBeansContext == null)
        {
            webBeansContext = WebBeansContext.getInstance();
        }
        return WebBeansContext.getInstance();
    }
}
