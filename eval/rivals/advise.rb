# Asks both tools for advice on every /statements/*.sql and prints one CSV line per suggested index.
# A line without a table means: no index. The connection comes from the PG* environment variables.
require "csv"
require "json"
require "open3"
require "pg"

# The function is created only for this transaction, so nothing stays in the database.
INDEX_ADVISOR = File.read("/index_advisor.sql").sub("function index_advisor(", "function pg_temp.index_advisor(")

def index_advisor(sql)
  db = PG.connect
  db.exec("BEGIN")
  db.exec(INDEX_ADVISOR)
  row = db.exec_params("SELECT to_json(index_statements) AS indexes, to_json(errors) AS errors FROM pg_temp.index_advisor($1)", [sql]).first
  errors = JSON.parse(row["errors"])
  return [[], errors.join(" ")] if errors.any?
  indexes = JSON.parse(row["indexes"]).map do |ddl|
    ddl.match(/\ACREATE INDEX ON (\S+) USING btree \((.+)\)\z/)&.captures or raise "Unexpected answer: #{ddl}"
  end
  [indexes, nil]
ensure
  db&.exec("ROLLBACK")
  db&.close
end

def dexter(sql, *options)
  output, status = Open3.capture2e("dexter", "-d", ENV.fetch("PGDATABASE"), *options, "-s", sql)
  return [[], output.strip] unless status.success?
  [output.scan(/Index found: (\S+) \((.+?)\)/), nil]
end

# Dexter says "No new indexes found" also when it could not read or plan the statement. Its debug output tells.
def dexter_with_reason(sql)
  indexes, error = dexter(sql)
  return [indexes, error] if indexes.any? || error
  output, = Open3.capture2e("dexter", "-d", ENV.fetch("PGDATABASE"), "--log-level", "debug2", "-s", sql)
  [[], output[/Could not parse query|Could not run explain|Tables not present in current database|No tables/]]
end

puts %w[statement tool table columns error].to_csv
Dir["/statements/*.sql"].sort.each do |file|
  sql = File.read(file)
  id = File.basename(file, ".sql")
  {"index_advisor" => index_advisor(sql), "dexter" => dexter_with_reason(sql)}.each do |tool, (indexes, error)|
    if indexes.empty?
      puts [id, tool, nil, nil, error&.gsub(/\s+/, " ")].to_csv
    else
      indexes.each { |table, columns| puts [id, tool, table, columns, nil].to_csv }
    end
  end
end
