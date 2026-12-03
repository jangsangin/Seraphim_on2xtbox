package com.mi.onextbox.lsp.controlcentre;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

final class TileLayout {
    static final int COLUMNS = 4;
    static final int ROWS_PER_PAGE = 8;
    final int columns;
    final int rowsPerPage;

    TileLayout(int columns, int rowsPerPage) {
        this.columns = columns;
        this.rowsPerPage = rowsPerPage;
    }

    int page(Cell cell) { return cell.row() / rowsPerPage; }
    int pageRow(Cell cell) { return cell.row() % rowsPerPage; }

    static final int MAX_SAVED_ROWS = 512;
    static final List<Span> SIZES = List.of(Span.SMALL, Span.WIDE, Span.TALL, Span.LARGE,
            Span.FULL_WIDE, Span.FULL_LARGE);

    record Span(int columns, int rows) {
        static final Span SMALL = new Span(1, 1);
        static final Span WIDE = new Span(2, 1);
        static final Span TALL = new Span(1, 2);
        static final Span LARGE = new Span(2, 2);
        static final Span FULL_WIDE = new Span(4, 1);
        static final Span FULL_LARGE = new Span(4, 2);

        Span {
            if ((columns != 1 && columns != 2 && columns != COLUMNS) || rows < 1 || rows > 2) {
                throw new IllegalArgumentException("Invalid tile size");
            }
        }
    }

    record Position(int column, int row) {}

    record Cell(Position position, Span span) {
        int column() { return position.column(); }
        int row() { return position.row(); }
        Cell resize(Span size) { return new Cell(position, size); }
    }

    List<Cell> restore(List<Span> spans, List<Position> saved) {
        List<Cell> placements = new ArrayList<>(spans.size());
        for (int i = 0; i < spans.size(); i++) {
            Position position = saved.get(i);
            Cell cell = position == null ? null : new Cell(position, spans.get(i));
            placements.add(cell != null && isFree(cell, placements, null) ? cell : null);
        }
        // Reserve saved positions first so a newly added tile cannot displace them.
        for (int i = 0; i < spans.size(); i++) {
            if (placements.get(i) == null) {
                Cell next = firstFree(spans.get(i), placements, 0, MAX_SAVED_ROWS);
                if (next == null) throw new IllegalStateException("Quick settings grid is full");
                placements.set(i, next);
            }
        }
        return placements;
    }

    private Cell firstFree(Span span, List<Cell> occupied, int start, int rowLimit) {
        for (int row = start / columns; row <= rowLimit - span.rows(); row++) {
            for (int column = row == start / columns ? start % columns : 0;
                 column <= columns - span.columns(); column++) {
                Cell cell = new Cell(new Position(column, row), span);
                if (isFree(cell, occupied, null)) return cell;
            }
        }
        return null;
    }

    boolean isFree(Cell cell, List<Cell> occupied, Cell except) {
        if (!isWithinGrid(cell)) return false;
        for (Cell other : occupied) {
            if (other != null && other != except && overlaps(cell, other)) return false;
        }
        return true;
    }

    boolean isWithinGrid(Cell cell) {
        return cell.column() >= 0 && cell.row() >= 0
                && cell.column() <= columns - cell.span().columns()
                && pageRow(cell) + cell.span().rows() <= rowsPerPage
                && cell.row() <= MAX_SAVED_ROWS - cell.span().rows();
    }

    static int bottomRow(List<Cell> cells) {
        int bottom = 0;
        for (Cell cell : cells) bottom = Math.max(bottom, cell.row() + cell.span().rows());
        return bottom;
    }

    private static boolean overlaps(Cell a, Cell b) {
        return a.column() < b.column() + b.span().columns()
                && b.column() < a.column() + a.span().columns()
                && a.row() < b.row() + b.span().rows()
                && b.row() < a.row() + a.span().rows();
    }

    static Span resizeDetent(Span current, Set<Span> sizes, float columns, float rows) {
        Span closest = current;
        float score = Float.POSITIVE_INFINITY;
        for (Span size : sizes) {
            float dx = columns - size.columns(), dy = rows - size.rows();
            int change = Math.abs(size.columns() - current.columns())
                    + Math.abs(size.rows() - current.rows());
            // Hold the current size across a small band on either side of the midpoint.
            float distance = dx * dx + dy * dy + .18f * change;
            if (distance < score || (distance == score && size.equals(current))) {
                closest = size;
                score = distance;
            }
        }
        return closest;
    }

    List<Cell> afterResize(List<Cell> occupied, Cell original, Span size,
                                  Set<Cell> manuallyPlaced) {
        Cell resized = original.resize(size);
        if (size.columns() == columns && original.span().columns() == columns
                && size.rows() != original.span().rows()) {
            return resizeFullWidth(occupied, original, resized);
        }
        int right = size.columns() > original.span().columns() ? 1 : 0;
        int down = size.rows() > original.span().rows() ? 1 : 0;
        List<Cell> placements = displace(occupied, original, resized, right, down);
        if (placements == null) return null;
        Comparator<Integer> visualOrder = Comparator.comparingInt(i -> rank(occupied.get(i)));
        if (size.columns() < original.span().columns() || size.rows() < original.span().rows()) {
            List<Cell> compacted = new ArrayList<>(placements);
            List<Integer> automatic = new ArrayList<>();
            for (int i = 0; i < occupied.size(); i++) {
                Cell old = occupied.get(i);
                if (rank(old) > rank(original) && !manuallyPlaced.contains(old)) {
                    automatic.add(i);
                    compacted.set(i, null);
                }
            }
            automatic.sort(visualOrder);
            int start = rank(resized) + 1;
            for (int index : automatic) {
                Cell destination = firstFree(occupied.get(index).span(), compacted, start,
                        bottomRow(occupied));
                if (destination == null) return placements;
                compacted.set(index, destination);
                start = rank(destination) + 1;
            }
            return compacted;
        }
        return placements;
    }

    private List<Cell> resizeFullWidth(List<Cell> occupied, Cell original, Cell resized) {
        int oldBottom = original.row() + original.span().rows();
        int offset = resized.span().rows() - original.span().rows();
        int pageEnd = (page(original) + 1) * rowsPerPage;
        int rowLimit = Math.min(pageEnd, bottomRow(occupied));
        if (!isWithinGrid(resized)) return null;
        int stopRow = rowLimit;
        if (offset > 0) {
            boolean[] usedRows = new boolean[rowLimit];
            for (Cell cell : occupied) {
                if (page(cell) != page(original)) continue;
                for (int row = cell.row(); row < cell.row() + cell.span().rows(); row++) usedRows[row] = true;
            }
            stopRow = oldBottom;
            while (stopRow < rowLimit && usedRows[stopRow]) stopRow++;
            if (stopRow == pageEnd) return displace(occupied, original, resized, 0, 1);
        }
        List<Cell> placements = new ArrayList<>(occupied.size());
        for (Cell cell : occupied) {
            if (cell.equals(original)) {
                placements.add(resized);
            } else if (cell.row() >= oldBottom && cell.row() < stopRow) {
                placements.add(new Cell(new Position(cell.column(), cell.row() + offset), cell.span()));
            } else {
                placements.add(cell);
            }
        }
        return placements;
    }

    List<Cell> afterMove(List<Cell> occupied, Cell original, Cell target) {
        int towardOriginX = Integer.signum(original.column() - target.column());
        int towardOriginY = Integer.signum(original.row() - target.row());
        List<Cell> pushed = displace(occupied, original, target, towardOriginX, towardOriginY);
        return pushed != null ? pushed : reorder(occupied, original, target);
    }

    // 가까운 빈칸으로 밀어낼 수 없을 때: 겹친 타일부터 화면 순서대로 뒤쪽 빈자리로 흘려 보낸다.
    private List<Cell> reorder(List<Cell> occupied, Cell original, Cell target) {
        int self = occupied.indexOf(original);
        if (self < 0 || !isWithinGrid(target)) return null;
        List<Cell> placements = new ArrayList<>(occupied.size());
        for (int i = 0; i < occupied.size(); i++) placements.add(null);
        placements.set(self, target);
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < occupied.size(); i++) if (i != self) order.add(i);
        order.sort(Comparator.comparingInt(i -> rank(occupied.get(i))));
        for (int index : order) {
            Cell old = occupied.get(index);
            Cell destination = isFree(old, placements, null) ? old
                    : firstFree(old.span(), placements, rank(old), MAX_SAVED_ROWS);
            if (destination == null) destination = firstFree(old.span(), placements, 0, MAX_SAVED_ROWS);
            if (destination == null) return null;
            placements.set(index, destination);
        }
        return placements;
    }

    private List<Cell> displace(List<Cell> occupied, Cell original, Cell target,
                                       int preferX, int preferY) {
        if (!isWithinGrid(target) || !occupied.contains(original)) return null;
        int rowLimit = Math.max(bottomRow(occupied), target.row() + target.span().rows());
        List<Cell> placements = new ArrayList<>(occupied);
        List<Integer> displaced = new ArrayList<>();
        for (int i = 0; i < placements.size(); i++) {
            Cell cell = placements.get(i);
            if (cell.equals(original)) {
                placements.set(i, target);
            } else if (overlaps(target, cell)) {
                displaced.add(i);
                placements.set(i, null);
            }
        }
        displaced.sort(Comparator.comparingInt(i -> rank(occupied.get(i))));
        for (int index : displaced) {
            Cell destination = nearestFree(occupied.get(index), placements, preferX, preferY, rowLimit);
            if (destination == null) {
                destination = firstFree(occupied.get(index).span(), placements, rowLimit * columns, MAX_SAVED_ROWS);
                if (destination != null) rowLimit = destination.row() + destination.span().rows();
            }
            if (destination == null) return null;
            placements.set(index, destination);
        }
        return placements;
    }

    private int rank(Cell cell) { return cell.row() * columns + cell.column(); }

    private Cell nearestFree(Cell start, List<Cell> occupied, int preferX, int preferY, int rowLimit) {
        for (int distance = 1; distance < rowLimit + columns; distance++) {
            Cell best = null;
            int bestScore = Integer.MIN_VALUE;
            int firstRow = Math.max(0, start.row() - distance);
            int lastRow = Math.min(rowLimit - start.span().rows(), start.row() + distance);
            for (int row = firstRow; row <= lastRow; row++) {
                int dy = row - start.row();
                for (int col = 0; col <= columns - start.span().columns(); col++) {
                    int dx = col - start.column();
                    if (Math.abs(dx) + Math.abs(dy) != distance) continue;
                    int score = preferX * dx + preferY * dy;
                    Cell candidate = new Cell(new Position(col, row), start.span());
                    if (score > bestScore && isFree(candidate, occupied, null)) {
                        best = candidate;
                        bestScore = score;
                    }
                }
            }
            if (best != null) return best;
        }
        return null;
    }
}
