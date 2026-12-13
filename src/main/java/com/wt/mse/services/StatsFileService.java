package com.wt.mse.services;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

public class StatsFileService
{
    /** A {@code <uuid>.json} stats file, with what is needed to tell whether it changed since it was last read. */
    public record StatFile(UUID uuid, Path path, long size, long lastModified) {}

    /** Lists the stats files in the folder. Files whose name is not a UUID are ignored. A missing folder means no files. */
    public List<StatFile> listStatFiles(Path dirPath) throws IOException
    {
        if(!Files.isDirectory(dirPath))
        {
            return List.of();
        }

        List<StatFile> files = new ArrayList<>();
        try(Stream<Path> stream = Files.list(dirPath))
        {
            for(Path path : (Iterable<Path>) stream::iterator)
            {
                String fileName = path.getFileName().toString();
                if(!fileName.endsWith(".json"))
                {
                    continue;
                }

                UUID uuid;
                try
                {
                    uuid = UUID.fromString(fileName.substring(0, fileName.length() - ".json".length()));
                }
                catch(IllegalArgumentException e)
                {
                    continue;
                }

                BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class);
                if(attributes.isRegularFile())
                {
                    files.add(new StatFile(uuid, path, attributes.size(), attributes.lastModifiedTime().toMillis()));
                }
            }
        }
        return files;
    }

    public String getJsonString(Path file) throws IOException //reads json file into string
    {
        return Files.readString(file, StandardCharsets.UTF_8);
    }
}
