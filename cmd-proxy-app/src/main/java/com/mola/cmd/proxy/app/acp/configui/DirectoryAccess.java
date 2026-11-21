package com.mola.cmd.proxy.app.acp.configui;

import com.alibaba.fastjson.JSONObject;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;

/** Filesystem operations run in the environment selected by ConfigUI's proxy. */
final class DirectoryAccess {
    static Path path(String value) {
        if (value == null || value.trim().isEmpty()) throw new IllegalArgumentException("目录不能为空");
        return Paths.get(value.trim()).toAbsolutePath().normalize();
    }

    static JSONObject check(String value) {
        try {
            Path path = path(value);
            BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class);
            if (!attrs.isDirectory()) return result(false, "NOT_DIRECTORY", "该路径是文件，不是目录", path);
            try (DirectoryStream<Path> ignored = Files.newDirectoryStream(path)) {
                return result(true, "AVAILABLE", "目录可用", path);
            }
        } catch (NoSuchFileException e) {
            return result(false, "NOT_FOUND", "目录不存在", null);
        } catch (Exception e) {
            return failure(e);
        }
    }

    static JSONObject create(JSONObject request) {
        try {
            if (request == null) throw new IllegalArgumentException("请提供目录路径");
            Path target;
            boolean child = request.containsKey("parent");
            if (child) {
                Path parent = path(request.getString("parent"));
                String name = request.getString("name");
                if (name == null || name.trim().isEmpty()) throw new IllegalArgumentException("请输入文件夹名称");
                name = name.trim();
                if (name.equals(".") || name.equals("..") || name.contains("/") || name.contains("\\")) {
                    throw new IllegalArgumentException("请输入一级文件夹名称，不能包含路径分隔符");
                }
                target = parent.resolve(name);
                if (!target.getParent().equals(parent)) throw new IllegalArgumentException("文件夹名称无效");
                Files.createDirectory(target);
            } else {
                target = path(request.getString("path"));
                if (Files.exists(target)) throw new FileAlreadyExistsException(target.toString());
                // Explicit user action supports typed paths with missing ancestors.
                Files.createDirectories(target);
            }
            return result(true, "CREATED", "目录已创建，可使用", target);
        } catch (Exception e) {
            return failure(e);
        }
    }

    static JSONObject failure(Exception e) {
        if (e instanceof FileAlreadyExistsException) return result(false, "ALREADY_EXISTS", "同名文件或文件夹已存在", null);
        if (e instanceof AccessDeniedException || e instanceof SecurityException) return result(false, "ACCESS_DENIED", "没有访问或创建该目录的权限", null);
        if (e instanceof NotDirectoryException) return result(false, "NOT_DIRECTORY", "路径中包含文件，无法作为目录使用", null);
        if (e instanceof NoSuchFileException) return result(false, "NOT_FOUND", "父目录不存在，请重新选择", null);
        if (e instanceof InvalidPathException) return result(false, "INVALID_PATH", "目录路径格式无效", null);
        if (e instanceof IllegalArgumentException) return result(false, "INVALID_PATH", e.getMessage(), null);
        return result(false, "IO_ERROR", "无法访问或创建目录，请检查路径及权限", null);
    }

    private static JSONObject result(boolean ok, String code, String message, Path path) {
        JSONObject result = new JSONObject(true);
        result.put("ok", ok);
        result.put("code", code);
        result.put("message", message);
        if (path != null) result.put("path", path.toString());
        return result;
    }
}
