package com.king.ksqltool;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

public class Main {
    public static void main(String[] args) {
        StringBuilder out = new StringBuilder();
        try {
            String dbPath = args[0];
            SQLiteDatabase db = SQLiteDatabase.openDatabase(dbPath, null, SQLiteDatabase.OPEN_READWRITE);
            if (args.length == 1) {
                Cursor c = db.rawQuery("select type,name,sql from sqlite_master where sql is not null", null);
                while (c.moveToNext()) {
                    out.append("## ").append(c.getString(0)).append(" / ").append(c.getString(1)).append("\n");
                    out.append(c.getString(2)).append("\n");
                }
                c.close();
            } else if (args[1].startsWith("@")) {
                java.io.BufferedReader br = new java.io.BufferedReader(
                        new java.io.InputStreamReader(new java.io.FileInputStream(args[1].substring(1)), "UTF-8"));
                StringBuilder all = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) all.append(line).append("\n");
                br.close();
                String[] stmts = all.toString().split(";\n|;\r\n");
                for (String s : stmts) {
                    String t = s.trim();
                    if (t.isEmpty() || t.startsWith("--")) continue;
                    if (t.toLowerCase().startsWith("select")) {
                        Cursor c = db.rawQuery(t, null);
                        int n = c.getColumnCount();
                        out.append("cols=").append(n).append("\n");
                        while (c.moveToNext()) {
                            for (int i = 0; i < n; i++) {
                                out.append(c.isNull(i) ? "<null>" : c.getString(i)).append("\t");
                            }
                            out.append("\n");
                        }
                        c.close();
                    } else {
                        db.execSQL(t);
                        out.append("executed: ").append(t).append("\n");
                    }
                }
            } else {
                String sql = args[1];
                if (sql.trim().toLowerCase().startsWith("select")) {
                    Cursor c = db.rawQuery(sql, null);
                    int n = c.getColumnCount();
                    out.append("cols=").append(n).append("\n");
                    while (c.moveToNext()) {
                        for (int i = 0; i < n; i++) {
                            out.append(c.isNull(i) ? "<null>" : c.getString(i)).append("\t");
                        }
                        out.append("\n");
                    }
                    c.close();
                } else {
                    db.execSQL(sql);
                    out.append("executed: ").append(sql).append("\n");
                }
            }
            db.close();
        } catch (Throwable t) {
            out.append("ERR ").append(t.toString()).append("\n");
            StackTraceElement[] st = t.getStackTrace();
            for (int i = 0; i < st.length && i < 6; i++) out.append("  at ").append(st[i].toString()).append("\n");
        }
        System.out.println(out.toString());
    }
}
