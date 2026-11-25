import java.nio.file.*; import java.net.URI; import java.util.Map;
class ZipFsProbe { public static void main(String[] args) throws Exception {
 Path file=Path.of(args[0]); System.out.println("readable="+Files.isReadable(file));
 System.out.println("real="+file.toRealPath());
 try(var fs=FileSystems.newFileSystem(file,Map.of())) { System.out.println("opened="+Files.exists(fs.getPath("/"))); }
 System.out.println("closed=ok"); }}