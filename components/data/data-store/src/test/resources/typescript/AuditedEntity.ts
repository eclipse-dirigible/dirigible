@Entity("Audited")
@Table("AUDITED")
export class Audited {

    @Id()
    @Generated("sequence")
    @Column({ name: "AUDITED_ID", type: "long" })
    public id: number;

    @Column({ name: "AUDITED_NAME", type: "string" })
    public name: string;

    @Column({ name: "AUDITED_CREATED_AT", type: "timestamp" })
    @CreatedAt()
    public createdAt: Date;

    @Column({ name: "AUDITED_CREATED_BY", type: "string" })
    @CreatedBy()
    public createdBy: string;
}
